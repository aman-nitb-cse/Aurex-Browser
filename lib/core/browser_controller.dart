import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:uuid/uuid.dart';
import 'adblock_engine.dart';
import 'aurex_crypto.dart';
import 'bookmarks_html.dart';
import 'browser_models.dart';
import 'chunked_downloader.dart';
import 'drive_sync.dart';
import 'favicon_cache.dart';
import 'feed_parser.dart';
import 'native_bridge.dart';
import 'omnibar_suggestions.dart';
import 'page_ai_engine.dart';
import 'page_translator.dart';
import 'page_watcher.dart';
import 'security_auditor.dart';
import 'table_exporter.dart';

/// Platform-agnostic command interface implemented by `AurexWebEngineView` for each active tab.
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
  Future<ReaderArticle?> extractReaderArticle();
  Future<void> setZoomPercent(int percent);
  Future<void> setAudioMuted(bool muted);
  Future<String> evalJs(String source);
  Future<String?> getPageHtml();
  Future<void> setUserAgentProfile(UserAgentProfile profile);
  Future<void> printPage();
  Future<void> scrollToTop();
  Future<String> getSelectedText();
  Future<List<TranslatableNode>> extractTranslatableNodes();
  Future<void> applyTranslatedNodes(Map<int, String> translated);
  Future<void> revertTranslatedNodes();
  Future<void> setAutoScroll(int speed);
  Future<List<GrabbedResource>> extractPageResources();
  Future<void> clearCurrentSiteStorage();
  Future<List<TabHistoryStep>> getTabBackForwardHistory();
  Future<void> goToHistoryOffset(int steps);
  Future<String> highlightSelection(String colorHex);
  Future<void> applySavedHighlights(List<WebHighlight> highlights);
  Future<String> collectPerfMetrics();
  Future<bool> speakWebSpeech(String text, double rate);
  Future<void> stopWebSpeech();
  Future<void> setBionicReading(bool enabled);
  Future<int> setVideoSpeed(double speed);
  Future<int> setVideoLoop(bool loop);
  Future<bool> requestVideoPip();
  Future<Uint8List?> captureVideoFramePng();
  Future<void> setPageColorFilter(PageColorFilter filter);
  Future<String> extractDesignPalette();
  Future<List<ExtractedTable>> extractHtmlTables();
  Future<String> readEditableStorage();
  Future<void> setLocalStorageItem(String key, String value);
  Future<void> removeLocalStorageItem(String key);
  Future<void> setCookieItem(String key, String value);
  Future<void> deleteCookieItem(String key);
  Future<PageSeoMetadata> extractOutlineAndSeo();
  Future<bool> scrollToHeading(int hid);
  Future<bool> injectSnippetText(String text);
  Future<void> applyLiveCss(String css);
  Future<int> applyAudioEq({
    required int gainPercent,
    required double bassDb,
    required double midDb,
    required double trebleDb,
  });
  Future<void> setLayoutOutline(bool enabled);
  Future<void> setBoxModelInspector(bool enabled);
}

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
  static const _kShowHomeBtn = 'ab_show_home_btn';
  static const _kBackupFreq = 'ab_backup_freq';
  static const _kSyncEmail = 'ab_sync_email';
  static const _kSyncName = 'ab_sync_name';
  static const _kLastSyncMs = 'ab_last_sync_ms';
  static const _kNormalBrightness = 'ab_norm_bright';
  static const _kNormalVolume = 'ab_norm_vol';
  static const _kPrivateBrightness = 'ab_priv_bright';
  static const _kPrivateVolume = 'ab_priv_vol';
  static const _kWorkspaces = 'ab_workspaces_v1';
  static const _kActiveWorkspaceId = 'ab_active_workspace_id';
  static const _kSiteOverrides = 'ab_site_overrides_v1';
  static const _kCustomBlockHosts = 'ab_custom_block_hosts_v1';
  static const _kSearchSuggest = 'ab_search_suggest_on';
  static const _kReadingList = 'ab_reading_list_v1';
  static const _kUserscripts = 'ab_userscripts_v1';
  static const _kStripTracking = 'ab_strip_tracking_on';
  static const _kMemorySaver = 'ab_memory_saver_on';
  static const _kHttpsOnly = 'ab_https_only_on';
  static const _kAntiFingerprint = 'ab_anti_fingerprint_on';
  static const _kTotalStripped = 'ab_total_stripped';
  static const _kTotalHttpsUpgrades = 'ab_total_https_upgrades';
  static const _kPageNotes = 'ab_page_notes_v1';
  static const _kSavedSessions = 'ab_saved_sessions_v1';
  static const _kCustomBangs = 'ab_custom_bangs_v1';
  static const _kTopAddressBar = 'ab_top_address_bar_mobile';
  static const _kFeedSubs = 'ab_feed_subs_v1';
  static const _kWebHighlights = 'ab_web_highlights_v1';
  static const _kPrivatePinHash = 'ab_private_pin_hash_v1';
  static const _kFocusBlockedHosts = 'ab_focus_blocked_hosts_v1';
  static const _kNightFilter = 'ab_night_filter_v1';
  static const _kStartWidgets = 'ab_start_widgets_on';
  static const _kAccentColor = 'ab_accent_color_v1';
  static const _kAiProvider = 'ab_ai_provider_v1';
  static const _kAiApiKey = 'ab_ai_key_local_v1';
  static const _kAiModel = 'ab_ai_model_v1';
  static const _kAiEndpoint = 'ab_ai_endpoint_v1';
  static const _kWatchedPages = 'ab_watched_pages_v1';
  static const _kTextSnippets = 'ab_text_snippets_v1';

  final _uuid = const Uuid();
  final downloader = ChunkedDownloader();
  final drive = BrowserDriveSync();
  final Map<String, TabWebCommands> _webHandles = {};

  SharedPreferences? _sp;
  bool isInitialized = false;
  bool aurexVaultInstalled = false;

  int themeMode = AurexThemeModes.dark;
  int accentColorValue = 0xFF0A84FF;
  double bgGlow = 1.0;
  bool adBlockEnabled = true;
  bool forceDarkWeb = false;
  bool builtInPlayerEnabled = true;
  bool compactNavPill = false;
  bool showHomeButton = false;
  bool topAddressBarMobile = false;
  bool startPageWidgetsEnabled = true;
  NightFilterPreset nightFilterPreset = NightFilterPreset.off;
  bool searchSuggestionsEnabled = true;
  bool stripTrackingParamsEnabled = true;
  bool memorySaverEnabled = true;
  bool httpsOnlyMode = true;
  bool antiFingerprintEnabled = true;
  int totalTrackersStripped = 0;
  int totalHttpsUpgrades = 0;
  SearchEngine searchEngine = SearchEngine.google;
  StartWallpaperPreset wallpaperPreset = StartWallpaperPreset.daybreak;
  Uint8List? customWallpaperBytes;
  int totalAdsBlocked = 0;

  // Separate Normal vs Private Video Brightness & Volume memory
  double normalVideoBrightness = 0.65;
  double normalVideoVolume = 0.65;
  double privateVideoBrightness = 0.40;
  double privateVideoVolume = 0.35;

  // Google Drive AXB4 Sync state
  BackupFrequency backupFrequency = BackupFrequency.live;
  String syncEmail = '';
  String syncDisplayName = '';
  int lastSyncedAtMs = 0;
  bool isSyncing = false;
  Timer? _syncDebounce;

  List<BrowserWorkspace> workspaces = const [
    BrowserWorkspace(id: 'personal', name: 'Personal', colorValue: 0xFF0A84FF),
    BrowserWorkspace(id: 'coding', name: 'Coding', colorValue: 0xFF30D158),
    BrowserWorkspace(id: 'study', name: 'Study', colorValue: 0xFFAF52DE),
  ];
  String activeWorkspaceId = 'personal';

  List<BrowserTab> tabs = [];
  String activeTabId = '';
  String? splitTabId; // Desktop Split-View secondary tab
  final List<ClosedTabRecord> recentlyClosedTabs = [];
  final Map<String, List<ConsoleLogEntry>> _consoleLogs = {};

  Map<String, SiteOverride> siteOverrides = {};
  Set<String> customBlockHosts = {};

  List<BookmarkItem> bookmarks = [];
  List<HistoryEntry> history = [];
  List<WatchHistoryItem> watchHistory = [];
  List<ReadingListItem> readingList = [];
  List<AurexUserscript> userscripts = [];
  List<PageNote> pageNotes = [];
  List<SavedSession> savedSessions = [];
  List<CustomBang> customBangs = [];
  List<FeedSubscription> feedSubscriptions = [];
  List<FeedArticle> feedArticles = [];
  bool feedsLoading = false;
  List<WebHighlight> webHighlights = [];
  List<WatchedPage> watchedPages = [];
  bool checkingWatchedPages = false;
  List<TextSnippet> textSnippets = [];
  List<DownloadTask> downloads = [];

  // Private Tabs 4-Digit PIN Lock (cross-platform SHA-256)
  String _privatePinHash = '';
  bool _privateUnlocked = true;

  // Focus / Pomodoro Timer & Distraction Blocker
  Timer? _focusTimer;
  int focusRemainingSeconds = 0;
  int focusTotalSeconds = 0;
  String focusLabel = 'Deep Focus';
  Set<String> focusBlockedHosts = {
    'instagram.com',
    'x.com',
    'twitter.com',
    'tiktok.com',
    'facebook.com',
    'reddit.com',
  };
  final Set<String> _focusAllowedOnceHosts = {};

  // Text-to-Speech active state
  bool isSpeaking = false;

  // Per-Tab Auto-Refresh Timers
  final Map<String, Timer> _autoRefreshTimers = {};
  final Map<String, int> _autoRefreshRemaining = {};

  // Live Blocked Domains Ring Buffer (for Privacy Dashboard inspection)
  final List<BlockedRequestLog> recentBlockedLogs = [];

  // Aurex AI Assistant Settings (API keys stay 100% local on device, never uploaded in cloud sync)
  AiProvider aiProvider = AiProvider.offline;
  String aiApiKey = '';
  String aiModelName = '';
  String aiCustomEndpoint = '';

  Future<SharedPreferences> _prefs() async => _sp ??= await SharedPreferences.getInstance();

  bool get isDriveConnected => drive.isConnected;

  BrowserTab get activeTab {
    for (final t in tabs) {
      if (t.id == activeTabId) return t;
    }
    if (tabs.isNotEmpty) return tabs.first;
    final fresh = BrowserTab(id: _uuid.v4(), createdAtMs: DateTime.now().millisecondsSinceEpoch);
    tabs = [fresh];
    activeTabId = fresh.id;
    return fresh;
  }

  int get activeTabIndex {
    final idx = tabs.indexWhere((t) => t.id == activeTabId);
    return idx < 0 ? 0 : idx;
  }

  List<BrowserTab> get normalTabs => tabs.where((t) => !t.isPrivate).toList(growable: false);
  List<BrowserTab> get privateTabs => tabs.where((t) => t.isPrivate).toList(growable: false);

  BrowserWorkspace get activeWorkspace {
    for (final w in workspaces) {
      if (w.id == activeWorkspaceId) return w;
    }
    return workspaces.first;
  }

  /// Normal tabs for the active workspace, with Pinned Tabs cleanly sorted to the top.
  List<BrowserTab> get workspaceNormalTabs {
    final list = tabs.where((t) => !t.isPrivate && t.workspaceId == activeWorkspaceId).toList();
    list.sort((a, b) {
      if (a.isPinned != b.isPinned) return a.isPinned ? -1 : 1;
      return a.createdAtMs.compareTo(b.createdAtMs);
    });
    return list;
  }

  BrowserTab? get splitTab {
    final id = splitTabId;
    if (id == null || id == activeTabId) return null;
    for (final t in tabs) {
      if (t.id == id) return t;
    }
    return null;
  }

  List<ConsoleLogEntry> consoleLogsFor(String tabId) =>
      List.unmodifiable(_consoleLogs[tabId] ?? const <ConsoleLogEntry>[]);

  int get sleepingTabsCount => tabs.where((t) => t.isSleeping).length;
  int get awakeWebTabsCount => tabs.where((t) => !t.isStartPage && !t.isSleeping).length;
  int get unreadReadingCount => readingList.where((r) => !r.isRead).length;
  int get changedWatchedCount => watchedPages.where((w) => w.hasChanged).length;

  List<AurexUserscript> matchingUserscriptsFor(String host) =>
      userscripts.where((s) => s.enabled && s.matchesHost(host)).toList(growable: false);

  List<PageNote> notesForHost(String host) {
    final h = host.trim().toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (h.isEmpty) return const [];
    return pageNotes.where((n) => n.host.toLowerCase() == h).toList(growable: false);
  }

  bool get hasPrivateLock => _privatePinHash.isNotEmpty;
  bool get isPrivateLocked => hasPrivateLock && !_privateUnlocked;
  bool get focusActive => focusRemainingSeconds > 0;

  String get focusTimeFormatted {
    final m = focusRemainingSeconds ~/ 60;
    final s = focusRemainingSeconds % 60;
    return '${m.toString().padLeft(2, '0')}:${s.toString().padLeft(2, '0')}';
  }

  bool isHostBlockedByFocus(String host) {
    if (!focusActive) return false;
    final h = host.trim().toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (h.isEmpty || _focusAllowedOnceHosts.contains(h)) return false;
    for (final blocked in focusBlockedHosts) {
      if (h == blocked || h.endsWith('.$blocked')) return true;
    }
    return false;
  }

  List<WebHighlight> highlightsForUrl(String url) {
    final norm = cleanUrlForPrivacy(url).trim().toLowerCase();
    if (norm.isEmpty) return const [];
    return webHighlights.where((h) => h.url.trim().toLowerCase() == norm).toList(growable: false);
  }

  int autoRefreshRemainingFor(String tabId) => _autoRefreshRemaining[tabId] ?? 0;

  List<WebHighlight> highlightsForHost(String host) {
    final h = host.trim().toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (h.isEmpty) return const [];
    return webHighlights.where((x) => x.host.toLowerCase() == h).toList(growable: false);
  }

  bool isAdBlockEnabledForHost(String host) {
    final h = host.trim().toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (h.isNotEmpty && siteOverrides.containsKey(h)) {
      final ov = siteOverrides[h]!.adBlockEnabled;
      if (ov != null) return ov;
    }
    return adBlockEnabled;
  }

  bool isForceDarkEnabledForHost(String host) {
    final h = host.trim().toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (h.isNotEmpty && siteOverrides.containsKey(h)) {
      final ov = siteOverrides[h]!.forceDarkEnabled;
      if (ov != null) return ov;
    }
    return forceDarkWeb;
  }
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
    accentColorValue = sp.getInt(_kAccentColor) ?? 0xFF0A84FF;
    bgGlow = (sp.getDouble(_kBgGlow) ?? 1.0).clamp(0.0, 1.0);
    adBlockEnabled = sp.getBool(_kAdBlock) ?? true;
    forceDarkWeb = sp.getBool(_kForceDark) ?? false;
    builtInPlayerEnabled = sp.getBool(_kBuiltInPlayer) ?? true;
    compactNavPill = sp.getBool(_kCompactPill) ?? false;
    showHomeButton = sp.getBool(_kShowHomeBtn) ?? false;
    topAddressBarMobile = sp.getBool(_kTopAddressBar) ?? false;
    startPageWidgetsEnabled = sp.getBool(_kStartWidgets) ?? true;
    nightFilterPreset = NightFilterPreset.fromName(sp.getString(_kNightFilter));
    aiProvider = AiProvider.fromName(sp.getString(_kAiProvider));
    aiApiKey = sp.getString(_kAiApiKey) ?? '';
    aiModelName = sp.getString(_kAiModel) ?? '';
    aiCustomEndpoint = sp.getString(_kAiEndpoint) ?? '';
    searchSuggestionsEnabled = sp.getBool(_kSearchSuggest) ?? true;
    stripTrackingParamsEnabled = sp.getBool(_kStripTracking) ?? true;
    memorySaverEnabled = sp.getBool(_kMemorySaver) ?? true;
    httpsOnlyMode = sp.getBool(_kHttpsOnly) ?? true;
    antiFingerprintEnabled = sp.getBool(_kAntiFingerprint) ?? true;
    totalTrackersStripped = sp.getInt(_kTotalStripped) ?? 0;
    totalHttpsUpgrades = sp.getInt(_kTotalHttpsUpgrades) ?? 0;

    // Load synced Page Notes
    final pnRaw = sp.getString(_kPageNotes);
    if (pnRaw != null && pnRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(pnRaw) as List).whereType<Map>();
        pageNotes = list.map((m) => PageNote.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }

    // Load Saved Tab Sessions
    final sessRaw = sp.getString(_kSavedSessions);
    if (sessRaw != null && sessRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(sessRaw) as List).whereType<Map>();
        savedSessions = list.map((m) => SavedSession.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }

    // Load RSS/Atom Feed Subscriptions
    final feedRaw = sp.getString(_kFeedSubs);
    if (feedRaw != null && feedRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(feedRaw) as List).whereType<Map>();
        feedSubscriptions = list.map((m) => FeedSubscription.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }

    // Load Watched Pages (Website Change Monitor)
    final wpWatchRaw = sp.getString(_kWatchedPages);
    if (wpWatchRaw != null && wpWatchRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(wpWatchRaw) as List).whereType<Map>();
        watchedPages = list.map((m) => WatchedPage.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }

    // Load Text Snippets & Quick-Fill Templates
    final snipRaw = sp.getString(_kTextSnippets);
    if (snipRaw != null && snipRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(snipRaw) as List).whereType<Map>();
        textSnippets = list.map((m) => TextSnippet.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    } else {
      final now = DateTime.now().millisecondsSinceEpoch;
      textSnippets = [
        TextSnippet(
          id: 'snip_bug',
          label: 'Bug Report Template',
          shortcut: '/bug',
          content: '**Steps to Reproduce:**\n1. \n2. \n\n**Expected:** \n**Actual:** ',
          createdAtMs: now,
        ),
        TextSnippet(
          id: 'snip_code',
          label: 'Markdown Code Block',
          shortcut: '/code',
          content: '```cpp\n// paste code here\n```',
          createdAtMs: now,
        ),
      ];
    }

    // Load Persistent Web Highlights
    final hlRaw = sp.getString(_kWebHighlights);
    if (hlRaw != null && hlRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(hlRaw) as List).whereType<Map>();
        webHighlights = list.map((m) => WebHighlight.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }

    // Load Private Tabs PIN Lock hash
    _privatePinHash = sp.getString(_kPrivatePinHash) ?? '';
    _privateUnlocked = _privatePinHash.isEmpty;

    // Load Focus Blocker domains
    final fbRaw = sp.getString(_kFocusBlockedHosts);
    if (fbRaw != null && fbRaw.isNotEmpty) {
      try {
        final parsed = (jsonDecode(fbRaw) as List).whereType<String>().map((s) => s.toLowerCase()).toSet();
        if (parsed.isNotEmpty) focusBlockedHosts = parsed;
      } catch (_) {}
    }

    // Load Custom Quick-Bangs (seed developer favorites on first run)
    final bangRaw = sp.getString(_kCustomBangs);
    if (bangRaw != null && bangRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(bangRaw) as List).whereType<Map>();
        customBangs = list.map((m) => CustomBang.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    } else {
      customBangs = const [
        CustomBang(id: 'cb_cf', trigger: '!cf', label: 'Codeforces', urlTemplate: 'https://codeforces.com/search?query={q}'),
        CustomBang(id: 'cb_pub', trigger: '!pub', label: 'pub.dev', urlTemplate: 'https://pub.dev/packages?q={q}'),
        CustomBang(id: 'cb_mdn', trigger: '!mdn', label: 'MDN Docs', urlTemplate: 'https://developer.mozilla.org/en-US/search?q={q}'),
      ];
    }

    // Load offline reading list
    final rlRaw = sp.getString(_kReadingList);
    if (rlRaw != null && rlRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(rlRaw) as List).whereType<Map>();
        readingList = list.map((m) => ReadingListItem.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }

    // Load userscripts (seed built-in presets on first run)
    final usRaw = sp.getString(_kUserscripts);
    if (usRaw != null && usRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(usRaw) as List).whereType<Map>();
        userscripts = list.map((m) => AurexUserscript.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }
    if (userscripts.isEmpty) {
      userscripts = AurexUserscript.defaultPresets();
    }

    // Load workspaces
    final wsRaw = sp.getString(_kWorkspaces);
    if (wsRaw != null && wsRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(wsRaw) as List).whereType<Map>();
        final parsed = list.map((m) => BrowserWorkspace.fromJson(Map<String, dynamic>.from(m))).toList();
        if (parsed.isNotEmpty) workspaces = parsed;
      } catch (_) {}
    }
    final savedWs = sp.getString(_kActiveWorkspaceId) ?? 'personal';
    activeWorkspaceId = workspaces.any((w) => w.id == savedWs) ? savedWs : workspaces.first.id;

    // Load per-site overrides
    final ovRaw = sp.getString(_kSiteOverrides);
    if (ovRaw != null && ovRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(ovRaw) as List).whereType<Map>();
        final map = <String, SiteOverride>{};
        for (final m in list) {
          final ov = SiteOverride.fromJson(Map<String, dynamic>.from(m));
          if (ov.host.isNotEmpty && !ov.isEmpty) map[ov.host] = ov;
        }
        siteOverrides = map;
      } catch (_) {}
    }

    // Load custom AdBlock domains
    final cbRaw = sp.getString(_kCustomBlockHosts);
    if (cbRaw != null && cbRaw.isNotEmpty) {
      try {
        customBlockHosts = (jsonDecode(cbRaw) as List).whereType<String>().map((s) => s.toLowerCase()).toSet();
      } catch (_) {}
    }
    searchEngine = SearchEngine.fromName(sp.getString(_kSearchEngine));
    wallpaperPreset = StartWallpaperPreset.fromName(sp.getString(_kWallpaperPreset));
    backupFrequency = BackupFrequency.fromName(sp.getString(_kBackupFreq));
    totalAdsBlocked = sp.getInt(_kTotalBlocked) ?? 0;

    normalVideoBrightness = (sp.getDouble(_kNormalBrightness) ?? 0.65).clamp(0.05, 1.0);
    normalVideoVolume = (sp.getDouble(_kNormalVolume) ?? 0.65).clamp(0.0, 1.0);
    privateVideoBrightness = (sp.getDouble(_kPrivateBrightness) ?? 0.40).clamp(0.05, 1.0);
    privateVideoVolume = (sp.getDouble(_kPrivateVolume) ?? 0.35).clamp(0.0, 1.0);

    syncEmail = sp.getString(_kSyncEmail) ?? '';
    syncDisplayName = sp.getString(_kSyncName) ?? '';
    lastSyncedAtMs = sp.getInt(_kLastSyncMs) ?? 0;
    if (syncEmail.isNotEmpty) {
      await drive.restoreCachedSession(syncEmail);
    }

    final wpB64 = sp.getString(_kWallpaperCustomB64);
    if (wpB64 != null && wpB64.isNotEmpty) {
      try {
        customWallpaperBytes = base64Decode(wpB64);
      } catch (_) {}
    }

    // Load bookmarks (seed defaults on first install)
    final bmRaw = sp.getString(_kBookmarks);
    if (bmRaw != null && bmRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(bmRaw) as List).whereType<Map>();
        bookmarks = list.map((m) => BookmarkItem.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }
    if (bookmarks.isEmpty) {
      final now = DateTime.now().millisecondsSinceEpoch;
      bookmarks = [
        BookmarkItem(id: _uuid.v4(), title: 'Google', url: 'https://www.google.com', folder: 'Quick Access', createdAtMs: now),
        BookmarkItem(id: _uuid.v4(), title: 'YouTube', url: 'https://m.youtube.com', folder: 'Quick Access', createdAtMs: now),
        BookmarkItem(id: _uuid.v4(), title: 'GitHub', url: 'https://github.com', folder: 'Dev', createdAtMs: now),
        BookmarkItem(id: _uuid.v4(), title: 'ChatGPT', url: 'https://chatgpt.com', folder: 'AI', createdAtMs: now),
        BookmarkItem(id: _uuid.v4(), title: 'Wikipedia', url: 'https://en.wikipedia.org', folder: 'Reading', createdAtMs: now),
        BookmarkItem(id: _uuid.v4(), title: 'Reddit', url: 'https://www.reddit.com', folder: 'Social', createdAtMs: now),
        BookmarkItem(id: _uuid.v4(), title: 'Amazon', url: 'https://www.amazon.in', folder: 'Shopping', createdAtMs: now),
        BookmarkItem(id: _uuid.v4(), title: 'LeetCode', url: 'https://leetcode.com', folder: 'Dev', createdAtMs: now),
      ];
    }

    // Load history
    final histRaw = sp.getString(_kHistory);
    if (histRaw != null && histRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(histRaw) as List).whereType<Map>();
        history = list.map((m) => HistoryEntry.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }

    // Load watch history
    final watchRaw = sp.getString(_kWatchHistory);
    if (watchRaw != null && watchRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(watchRaw) as List).whereType<Map>();
        watchHistory = list.map((m) => WatchHistoryItem.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }

    // Load downloads
    final dlRaw = sp.getString(_kDownloads);
    if (dlRaw != null && dlRaw.isNotEmpty) {
      try {
        final list = (jsonDecode(dlRaw) as List).whereType<Map>();
        downloads = list.map((m) => DownloadTask.fromJson(Map<String, dynamic>.from(m))).toList();
      } catch (_) {}
    }

    // Restore normal tabs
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

    isInitialized = true;
    notifyListeners();

    // Warm favicon disk cache
    unawaited(FaviconCache.instance.preloadDisk().then((_) {
      for (final b in bookmarks.take(16)) {
        if (b.host.isNotEmpty) unawaited(FaviconCache.instance.ensure(b.host));
      }
    }));

    // Handle Android http/https & pinned Web-App shortcut launches
    NativeBridge.setIncomingUrlHandler((url, webAppMode) {
      openNewTab(url: url, webAppMode: webAppMode);
    });
    final initial = await NativeBridge.consumeInitialLaunch();
    if (initial.url != null && initial.url!.isNotEmpty) {
      openNewTab(url: initial.url!, webAppMode: initial.webAppMode);
    }

    // Detect companion Aurex Vault app (Android)
    unawaited(NativeBridge.isAurexVaultInstalled().then((v) {
      if (v != aurexVaultInstalled) {
        aurexVaultInstalled = v;
        notifyListeners();
      }
    }));

    // Background silent Drive pull when Live Sync is enabled
    if (drive.isConnected && backupFrequency == BackupFrequency.live) {
      unawaited(restoreFromDrive(force: false));
    }
  }

  String cleanUrlForPrivacy(String url, {bool recordMetric = false}) {
    if (!stripTrackingParamsEnabled) return url;
    final cleaned = AdBlockEngine.stripTrackingParams(url);
    if (recordMetric && cleaned != url) {
      totalTrackersStripped++;
      unawaited(_prefs().then((sp) => sp.setInt(_kTotalStripped, totalTrackersStripped)));
    }
    return cleaned;
  }

  String _applyPrivacyUpgrades(String url) {
    var result = cleanUrlForPrivacy(url, recordMetric: true);
    if (httpsOnlyMode) {
      final up = AdBlockEngine.upgradeToHttpsIfSafe(result);
      if (up.upgraded) {
        result = up.url;
        totalHttpsUpgrades++;
        unawaited(_prefs().then((sp) => sp.setInt(_kTotalHttpsUpgrades, totalHttpsUpgrades)));
      }
    }
    return result;
  }

  String resolveOmnibarInput(String raw) {
    final s = raw.trim();
    if (s.isEmpty) return '';
    final bangUrl = OmnibarSuggestionsEngine.resolveBangUrl(s, customBangs: customBangs);
    if (bangUrl != null) return _applyPrivacyUpgrades(bangUrl);
    if (RegExp(r'^[a-zA-Z][a-zA-Z0-9+.-]*://').hasMatch(s)) {
      return _applyPrivacyUpgrades(s);
    }
    final hasSpace = s.contains(' ');
    final looksLikeHost = !hasSpace &&
        (s.startsWith('localhost') ||
            RegExp(r'^\d{1,3}(\.\d{1,3}){3}(:\d+)?(/.*)?$').hasMatch(s) ||
            (s.contains('.') && !s.startsWith('.') && !s.endsWith('.')));
    if (looksLikeHost) {
      final full = s.startsWith('localhost') ? 'http://$s' : 'https://$s';
      return _applyPrivacyUpgrades(full);
    }
    return '${searchEngine.queryPrefix}${Uri.encodeQueryComponent(s)}';
  }

  // ── Tab Operations ─────────────────────────────────────────────────────────
  BrowserTab openNewTab({
    String url = '',
    bool isPrivate = false,
    bool webAppMode = false,
    String? workspaceId,
    bool switchTo = true,
  }) {
    final resolved = url.trim().isEmpty ? '' : resolveOmnibarInput(url);
    final now = DateTime.now().millisecondsSinceEpoch;
    final t = BrowserTab(
      id: _uuid.v4(),
      workspaceId: workspaceId ?? activeWorkspaceId,
      url: resolved,
      title: resolved.isEmpty ? (isPrivate ? 'Private Tab' : 'Start Page') : resolved,
      isPrivate: isPrivate,
      webAppMode: webAppMode,
      lastActiveAtMs: now,
      createdAtMs: now,
    );
    tabs = [...tabs, t];
    if (switchTo) activeTabId = t.id;
    _enforceMemorySaver();
    notifyListeners();
    unawaited(_persistTabs());
    return t;
  }

  void selectTab(String tabId) {
    if (activeTabId == tabId || !tabs.any((t) => t.id == tabId)) return;
    activeTabId = tabId;
    final now = DateTime.now().millisecondsSinceEpoch;
    final idx = tabs.indexWhere((t) => t.id == tabId);
    if (idx >= 0) {
      final target = tabs[idx];
      if (!target.isPrivate && hasPrivateLock) {
        _privateUnlocked = false;
      }
      tabs = List<BrowserTab>.from(tabs)
        ..[idx] = target.copyWith(isSleeping: false, lastActiveAtMs: now);
    }
    _enforceMemorySaver();
    notifyListeners();
    unawaited(_persistTabs());
  }

  /// Tab Memory Saver: keeps up to 6 most-recently-used web tabs awake & sleeps older idle tabs
  /// (never sleeps active tab, split tab, or pinned tabs).
  void _enforceMemorySaver() {
    if (!memorySaverEnabled) return;
    const maxWarmWebTabs = 6;
    final candidates = tabs
        .where((t) =>
            !t.isStartPage &&
            !t.isSleeping &&
            !t.isPinned &&
            t.id != activeTabId &&
            t.id != splitTabId)
        .toList();
    if (candidates.length <= maxWarmWebTabs) return;
    candidates.sort((a, b) => a.lastActiveAtMs.compareTo(b.lastActiveAtMs));
    final toSleepCount = candidates.length - maxWarmWebTabs;
    final sleepIds = candidates.take(toSleepCount).map((t) => t.id).toSet();
    for (final sid in sleepIds) {
      _webHandles.remove(sid);
    }
    tabs = tabs.map((t) => sleepIds.contains(t.id) ? t.copyWith(isSleeping: true) : t).toList();
  }

  void sleepAllInactiveTabsNow() {
    var changed = false;
    final updated = <BrowserTab>[];
    for (final t in tabs) {
      if (!t.isStartPage && !t.isSleeping && !t.isPinned && t.id != activeTabId && t.id != splitTabId) {
        _webHandles.remove(t.id);
        updated.add(t.copyWith(isSleeping: true));
        changed = true;
      } else {
        updated.add(t);
      }
    }
    if (changed) {
      tabs = updated;
      notifyListeners();
    }
  }

  /// Switches cleanly to the previous (-1) or next (+1) tab (used by Swipe-on-Pill & desktop shortcuts).
  bool switchAdjacentTab(int delta) {
    if (tabs.length < 2) return false;
    final curIdx = activeTabIndex;
    final nextIdx = (curIdx + delta) % tabs.length;
    final wrapped = nextIdx < 0 ? nextIdx + tabs.length : nextIdx;
    if (wrapped == curIdx) return false;
    selectTab(tabs[wrapped].id);
    return true;
  }

  void togglePinTab(String tabId) {
    _updateTab(tabId, (t) => t.copyWith(isPinned: !t.isPinned));
    unawaited(_persistTabs());
  }

  BrowserTab? duplicateTab(String tabId) {
    final idx = tabs.indexWhere((t) => t.id == tabId);
    if (idx < 0) return null;
    final src = tabs[idx];
    return openNewTab(
      url: src.url,
      isPrivate: src.isPrivate,
      workspaceId: src.workspaceId,
      switchTo: true,
    );
  }

  void moveTabToWorkspace(String tabId, String targetWorkspaceId) {
    if (!workspaces.any((w) => w.id == targetWorkspaceId)) return;
    _updateTab(tabId, (t) => t.copyWith(workspaceId: targetWorkspaceId, isPrivate: false));
    unawaited(_persistTabs());
  }

  void setTabGroupTag(String tabId, String groupTag) {
    _updateTab(tabId, (t) => t.copyWith(groupTag: groupTag.trim()));
    unawaited(_persistTabs());
  }

  /// Selects the Nth tab (1-based; 9 selects last tab) in the active view — used by Cmd/Ctrl+1..9.
  void selectTabByShortcutNumber(int oneBased) {
    final list = activeTab.isPrivate ? privateTabs : workspaceNormalTabs;
    if (list.isEmpty) return;
    final idx = oneBased >= 9 ? list.length - 1 : (oneBased - 1).clamp(0, list.length - 1);
    selectTab(list[idx].id);
  }

  void selectWorkspace(String wsId) {
    if (activeWorkspaceId == wsId || !workspaces.any((w) => w.id == wsId)) return;
    activeWorkspaceId = wsId;
    final wsTabs = tabs.where((t) => !t.isPrivate && t.workspaceId == wsId).toList();
    if (wsTabs.isEmpty) {
      final fresh = BrowserTab(
        id: _uuid.v4(),
        workspaceId: wsId,
        createdAtMs: DateTime.now().millisecondsSinceEpoch,
      );
      tabs = [...tabs, fresh];
      activeTabId = fresh.id;
    } else {
      activeTabId = wsTabs.last.id;
    }
    notifyListeners();
    unawaited(_persistWorkspaces());
    unawaited(_persistTabs());
  }

  Future<void> addWorkspace(String name, int colorValue) async {
    final clean = name.trim();
    if (clean.isEmpty) return;
    final ws = BrowserWorkspace(
      id: _uuid.v4(),
      name: clean,
      colorValue: colorValue,
    );
    workspaces = [...workspaces, ws];
    selectWorkspace(ws.id);
    await _persistWorkspaces();
    _scheduleAutoSync();
  }

  Future<void> deleteWorkspace(String wsId) async {
    if (workspaces.length <= 1) return;
    final remaining = workspaces.where((w) => w.id != wsId).toList();
    if (remaining.isEmpty) return;
    final fallbackId = remaining.first.id;
    workspaces = remaining;
    tabs = tabs
        .map((t) => t.workspaceId == wsId ? t.copyWith(workspaceId: fallbackId) : t)
        .toList();
    if (activeWorkspaceId == wsId) activeWorkspaceId = fallbackId;
    notifyListeners();
    await _persistWorkspaces();
    await _persistTabs();
    _scheduleAutoSync();
  }

  void openSplitTab([String? secondaryTabId]) {
    if (secondaryTabId != null && secondaryTabId != activeTabId && tabs.any((t) => t.id == secondaryTabId)) {
      splitTabId = secondaryTabId;
      notifyListeners();
      return;
    }
    final others = tabs.where((t) => t.id != activeTabId && t.isPrivate == activeTab.isPrivate).toList();
    if (others.isNotEmpty) {
      splitTabId = others.last.id;
    } else {
      final t = openNewTab(isPrivate: activeTab.isPrivate, switchTo: false);
      splitTabId = t.id;
    }
    notifyListeners();
  }

  void closeSplitTab() {
    if (splitTabId == null) return;
    splitTabId = null;
    notifyListeners();
  }

  void closeTab(String tabId) {
    final idx = tabs.indexWhere((t) => t.id == tabId);
    if (idx < 0) return;
    final closing = tabs[idx];
    if (!closing.isPrivate && !closing.isStartPage) {
      recentlyClosedTabs.insert(
        0,
        ClosedTabRecord(
          url: closing.url,
          title: closing.title,
          workspaceId: closing.workspaceId,
          closedAtMs: DateTime.now().millisecondsSinceEpoch,
        ),
      );
      if (recentlyClosedTabs.length > 20) recentlyClosedTabs.removeLast();
    }
    _cancelAutoRefresh(tabId);
    _webHandles.remove(tabId);
    _consoleLogs.remove(tabId);
    if (splitTabId == tabId) splitTabId = null;

    final next = List<BrowserTab>.from(tabs)..removeAt(idx);
    if (next.isEmpty) {
      final fresh = BrowserTab(
        id: _uuid.v4(),
        workspaceId: activeWorkspaceId,
        createdAtMs: DateTime.now().millisecondsSinceEpoch,
      );
      tabs = [fresh];
      activeTabId = fresh.id;
    } else {
      tabs = next;
      if (activeTabId == tabId) {
        final sameWs = tabs.where((t) => t.isPrivate == closing.isPrivate && (closing.isPrivate || t.workspaceId == activeWorkspaceId)).toList();
        if (sameWs.isNotEmpty) {
          activeTabId = sameWs.last.id;
        } else {
          activeTabId = tabs[(idx - 1).clamp(0, tabs.length - 1)].id;
        }
      }
    }
    notifyListeners();
    unawaited(_persistTabs());
  }

  BrowserTab? reopenLastClosedTab() {
    if (recentlyClosedTabs.isEmpty) return null;
    final rec = recentlyClosedTabs.removeAt(0);
    final wsExists = workspaces.any((w) => w.id == rec.workspaceId);
    final targetWs = wsExists ? rec.workspaceId : activeWorkspaceId;
    if (activeWorkspaceId != targetWs) activeWorkspaceId = targetWs;
    return openNewTab(url: rec.url, workspaceId: targetWs, switchTo: true);
  }

  void closeAllTabs({required bool privateOnly}) {
    final kept = <BrowserTab>[];
    for (final t in tabs) {
      final shouldClose = t.isPrivate == privateOnly && (!t.isPinned || privateOnly);
      if (shouldClose) {
        if (!t.isPrivate && !t.isStartPage) {
          recentlyClosedTabs.insert(
            0,
            ClosedTabRecord(
              url: t.url,
              title: t.title,
              workspaceId: t.workspaceId,
              closedAtMs: DateTime.now().millisecondsSinceEpoch,
            ),
          );
        }
        _cancelAutoRefresh(t.id);
        _webHandles.remove(t.id);
        _consoleLogs.remove(t.id);
        if (splitTabId == t.id) splitTabId = null;
      } else {
        kept.add(t);
      }
    }
    if (recentlyClosedTabs.length > 20) {
      recentlyClosedTabs.removeRange(20, recentlyClosedTabs.length);
    }
    if (kept.isEmpty) {
      final fresh = BrowserTab(
        id: _uuid.v4(),
        workspaceId: activeWorkspaceId,
        createdAtMs: DateTime.now().millisecondsSinceEpoch,
      );
      tabs = [fresh];
      activeTabId = fresh.id;
    } else {
      tabs = kept;
      if (!tabs.any((t) => t.id == activeTabId)) activeTabId = tabs.last.id;
    }
    notifyListeners();
    unawaited(_persistTabs());
  }

  void navigateActive(String rawInput) {
    final resolved = resolveOmnibarInput(rawInput);
    if (resolved.isEmpty) return;
    final cur = activeTab;
    final wasStartPage = cur.isStartPage;
    _updateTab(cur.id, (t) => t.copyWith(url: resolved, isLoading: true, progress: 0.1, media: const []));
    if (!wasStartPage) {
      unawaited(_webHandles[cur.id]?.loadUrl(resolved));
    }
    unawaited(_persistTabs());
  }

  void goHomeActive() {
    final cur = activeTab;
    _cancelAutoRefresh(cur.id);
    _updateTab(
      cur.id,
      (t) => t.copyWith(
        url: '',
        title: cur.isPrivate ? 'Private Tab' : 'Start Page',
        isLoading: false,
        progress: 0,
        canGoBack: false,
        canGoForward: false,
        elementZapperActive: false,
        webAppMode: false,
        bionicReading: false,
        videoSpeed: 1.0,
        videoLoop: false,
        autoRefreshSec: 0,
        media: const [],
      ),
    );
    unawaited(_persistTabs());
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
    if (cur.canGoForward) await _webHandles[cur.id]?.goForward();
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
    unawaited(_persistTabs());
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
    unawaited(_persistTabs());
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
    await _webHandles[cur.id]?.clearFind();
  }

  Future<ReaderArticle?> extractReaderArticleActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return null;
    return await _webHandles[cur.id]?.extractReaderArticle();
  }

  Future<void> setZoomActive(int percent) async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    final clamped = percent.clamp(50, 200);
    _updateTab(cur.id, (t) => t.copyWith(zoomPercent: clamped));
    await _webHandles[cur.id]?.setZoomPercent(clamped);
  }

  Future<void> toggleMuteActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    final next = !cur.isMuted;
    _updateTab(cur.id, (t) => t.copyWith(isMuted: next));
    await _webHandles[cur.id]?.setAudioMuted(next);
  }

  Future<bool> openAurexVault() => NativeBridge.openAurexVault();

  void recordConsoleLog(String tabId, String level, String message) {
    final list = _consoleLogs.putIfAbsent(tabId, () => <ConsoleLogEntry>[]);
    list.add(ConsoleLogEntry(
      level: level,
      message: message,
      timestampMs: DateTime.now().millisecondsSinceEpoch,
    ));
    if (list.length > 150) list.removeAt(0);
    notifyListeners();
  }

  void clearConsoleLogs(String tabId) {
    _consoleLogs.remove(tabId);
    notifyListeners();
  }

  Future<String> evalJsActive(String source) async {
    final cur = activeTab;
    if (cur.isStartPage) return '(No webpage loaded)';
    recordConsoleLog(cur.id, 'eval', '> $source');
    final res = await _webHandles[cur.id]?.evalJs(source) ?? '(No response)';
    recordConsoleLog(cur.id, 'log', res);
    return res;
  }

  Future<String?> getPageHtmlActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return null;
    return _webHandles[cur.id]?.getPageHtml();
  }

  Future<String?> saveOfflineHtmlActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return null;
    final html = await getPageHtmlActive();
    if (html == null || html.isEmpty) return null;
    final slug = (cur.host.isNotEmpty ? cur.host : 'page').replaceAll(RegExp(r'[^a-z0-9]'), '_');
    final name = 'aurex_offline_${slug}_${DateTime.now().millisecondsSinceEpoch}.html';
    return NativeBridge.saveFileBytes(
      fileName: name,
      bytes: Uint8List.fromList(utf8.encode(html)),
      mime: 'text/html',
    );
  }

  Future<void> setSiteAdBlockOverride(String host, bool enabled) async {
    final h = host.trim().toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (h.isEmpty) return;
    final cur = siteOverrides[h] ?? SiteOverride(host: h);
    final updated = enabled == adBlockEnabled
        ? cur.copyWith(clearAdBlock: true)
        : cur.copyWith(adBlockEnabled: enabled);
    if (updated.isEmpty) {
      siteOverrides.remove(h);
    } else {
      siteOverrides[h] = updated;
    }
    notifyListeners();
    await _persistSiteOverrides();
    await reloadOrStopActive();
    _scheduleAutoSync();
  }

  Future<void> setSiteForceDarkOverride(String host, bool enabled) async {
    final h = host.trim().toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (h.isEmpty) return;
    final cur = siteOverrides[h] ?? SiteOverride(host: h);
    final updated = enabled == forceDarkWeb
        ? cur.copyWith(clearForceDark: true)
        : cur.copyWith(forceDarkEnabled: enabled);
    if (updated.isEmpty) {
      siteOverrides.remove(h);
    } else {
      siteOverrides[h] = updated;
    }
    notifyListeners();
    await _persistSiteOverrides();
    await _webHandles[activeTab.id]?.setForceDarkMode(enabled);
    _scheduleAutoSync();
  }

  Future<void> addCustomBlockHost(String rawDomain) async {
    var d = rawDomain.trim().toLowerCase();
    d = d.replaceFirst(RegExp(r'^https?://'), '').split('/').first.replaceFirst(RegExp(r'^www\.'), '');
    if (d.isEmpty || !d.contains('.')) return;
    customBlockHosts = {...customBlockHosts, d};
    notifyListeners();
    await _persistCustomBlockHosts();
    _scheduleAutoSync();
  }

  Future<void> removeCustomBlockHost(String domain) async {
    customBlockHosts = customBlockHosts.where((h) => h != domain).toSet();
    notifyListeners();
    await _persistCustomBlockHosts();
    _scheduleAutoSync();
  }

  Future<void> setSearchSuggestionsEnabled(bool on) async {
    searchSuggestionsEnabled = on;
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kSearchSuggest, on);
  }

  Future<void> setStripTrackingParamsEnabled(bool on) async {
    stripTrackingParamsEnabled = on;
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kStripTracking, on);
  }

  Future<void> setMemorySaverEnabled(bool on) async {
    memorySaverEnabled = on;
    if (on) {
      _enforceMemorySaver();
    }
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kMemorySaver, on);
  }

  Future<void> setUserAgentProfileActive(UserAgentProfile profile) async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    _updateTab(
      cur.id,
      (t) => t.copyWith(
        userAgentProfile: profile,
        desktopMode: profile == UserAgentProfile.macosChrome || profile == UserAgentProfile.windowsChrome,
      ),
    );
    await _webHandles[cur.id]?.setUserAgentProfile(profile);
  }

  Future<void> printActivePage() async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    await _webHandles[cur.id]?.printPage();
  }

  // ── Offline Reading List ───────────────────────────────────────────────────
  Future<ReadingListItem?> saveActiveToReadingList() async {
    final cur = activeTab;
    if (cur.isStartPage) return null;
    final article = await extractReaderArticleActive();
    if (article == null || article.blocks.isEmpty) return null;

    final now = DateTime.now().millisecondsSinceEpoch;
    final cleanUrl = cleanUrlForPrivacy(article.url.isNotEmpty ? article.url : cur.url);
    final item = ReadingListItem(
      id: _uuid.v4(),
      url: cleanUrl,
      title: article.title.isNotEmpty ? article.title : cur.title,
      siteName: article.siteName.isNotEmpty ? article.siteName : cur.host,
      byline: article.byline,
      readMinutes: article.readMinutes,
      wordCount: article.wordCount,
      blocks: article.blocks,
      isRead: false,
      savedAtMs: now,
    );
    readingList = [
      item,
      ...readingList.where((r) => r.url.toLowerCase() != cleanUrl.toLowerCase()),
    ].take(80).toList();
    notifyListeners();
    await _persistReadingList();
    _scheduleAutoSync();
    return item;
  }

  Future<void> toggleReadingListRead(String id) async {
    readingList = readingList
        .map((r) => r.id == id ? r.copyWith(isRead: !r.isRead) : r)
        .toList();
    notifyListeners();
    await _persistReadingList();
    _scheduleAutoSync();
  }

  Future<void> deleteReadingListItem(String id) async {
    readingList = readingList.where((r) => r.id != id).toList();
    notifyListeners();
    await _persistReadingList();
    _scheduleAutoSync();
  }

  // ── Custom Userscripts & Page Extensions ───────────────────────────────────
  Future<void> toggleUserscript(String id) async {
    userscripts = userscripts
        .map((s) => s.id == id ? s.copyWith(enabled: !s.enabled) : s)
        .toList();
    notifyListeners();
    await _persistUserscripts();
    _scheduleAutoSync();
  }

  Future<void> upsertUserscript(AurexUserscript script) async {
    final idx = userscripts.indexWhere((s) => s.id == script.id);
    if (idx >= 0) {
      userscripts = List<AurexUserscript>.from(userscripts)..[idx] = script;
    } else {
      userscripts = [script, ...userscripts];
    }
    notifyListeners();
    await _persistUserscripts();
    _scheduleAutoSync();
  }

  Future<void> deleteUserscript(String id) async {
    userscripts = userscripts.where((s) => s.id != id).toList();
    notifyListeners();
    await _persistUserscripts();
    _scheduleAutoSync();
  }

  // ── Phase 6: Privacy Hardening, Translate, Scroll-Top, Notes & HTML Bookmarks ─
  Future<void> setHttpsOnlyMode(bool on) async {
    httpsOnlyMode = on;
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kHttpsOnly, on);
  }

  Future<void> setAntiFingerprintEnabled(bool on) async {
    antiFingerprintEnabled = on;
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kAntiFingerprint, on);
  }

  Future<void> scrollToTopActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    await _webHandles[cur.id]?.scrollToTop();
  }

  Future<bool> translateActivePage(String targetLangCode) async {
    final cur = activeTab;
    if (cur.isStartPage) return false;
    final handle = _webHandles[cur.id];
    if (handle == null) return false;
    final nodes = await handle.extractTranslatableNodes();
    if (nodes.isEmpty) return false;
    final translated = await PageTranslator.translateNodes(nodes, targetLangCode);
    if (translated.isEmpty) return false;
    await handle.applyTranslatedNodes(translated);
    _updateTab(cur.id, (t) => t.copyWith(translatedLang: targetLangCode));
    return true;
  }

  Future<void> revertTranslationActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    await _webHandles[cur.id]?.revertTranslatedNodes();
    _updateTab(cur.id, (t) => t.copyWith(translatedLang: ''));
  }

  Future<PageNote?> clipSelectionToNoteActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return null;
    final sel = (await _webHandles[cur.id]?.getSelectedText() ?? '').trim();
    if (sel.isEmpty) return null;
    final now = DateTime.now().millisecondsSinceEpoch;
    final note = PageNote(
      id: _uuid.v4(),
      url: cleanUrlForPrivacy(cur.url),
      host: cur.host,
      title: cur.title.isNotEmpty ? 'Clip · ${cur.title}' : 'Web Clip',
      content: sel,
      createdAtMs: now,
      updatedAtMs: now,
    );
    pageNotes = [note, ...pageNotes].take(150).toList();
    notifyListeners();
    await _persistPageNotes();
    _scheduleAutoSync();
    return note;
  }

  Future<void> upsertPageNote(PageNote note) async {
    final idx = pageNotes.indexWhere((n) => n.id == note.id);
    if (idx >= 0) {
      pageNotes = List<PageNote>.from(pageNotes)..[idx] = note;
    } else {
      pageNotes = [note, ...pageNotes].take(150).toList();
    }
    notifyListeners();
    await _persistPageNotes();
    _scheduleAutoSync();
  }

  Future<void> deletePageNote(String id) async {
    pageNotes = pageNotes.where((n) => n.id != id).toList();
    notifyListeners();
    await _persistPageNotes();
    _scheduleAutoSync();
  }

  String exportBookmarksHtml() => BookmarksHtmlCodec.exportHtml(bookmarks);

  Future<int> importBookmarksHtml(String html) async {
    final parsed = BookmarksHtmlCodec.importHtml(html);
    if (parsed.isEmpty) return 0;
    final existingUrls = bookmarks.map((b) => b.url.trim().toLowerCase()).toSet();
    final added = <BookmarkItem>[];
    for (final b in parsed) {
      if (existingUrls.add(b.url.trim().toLowerCase())) {
        added.add(b);
      }
    }
    if (added.isEmpty) return 0;
    bookmarks = [...added, ...bookmarks];
    notifyListeners();
    await _persistBookmarks();
    _scheduleAutoSync();
    return added.length;
  }

  // ── Phase 7: Saved Sessions, Custom Bangs, Auto-Scroll, Page Grabber & Site Clear ──
  Future<SavedSession?> saveCurrentSession({
    required String name,
    bool allWorkspaces = false,
  }) async {
    final sourceTabs = (allWorkspaces ? normalTabs : workspaceNormalTabs)
        .where((t) => !t.isStartPage)
        .toList(growable: false);
    if (sourceTabs.isEmpty) return null;
    final cleanName = name.trim().isEmpty ? '${activeWorkspace.name} Session' : name.trim();
    final session = SavedSession(
      id: _uuid.v4(),
      name: cleanName,
      workspaceName: allWorkspaces ? 'All Spaces' : activeWorkspace.name,
      tabs: sourceTabs
          .map((t) => SavedSessionTab(title: t.title, url: t.url, isPinned: t.isPinned))
          .toList(growable: false),
      savedAtMs: DateTime.now().millisecondsSinceEpoch,
    );
    savedSessions = [session, ...savedSessions].take(40).toList();
    notifyListeners();
    await _persistSavedSessions();
    _scheduleAutoSync();
    return session;
  }

  void restoreSession(SavedSession session, {bool replaceCurrentWorkspace = false}) {
    if (session.tabs.isEmpty) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    final created = session.tabs.asMap().entries.map((e) {
      final t = e.value;
      return BrowserTab(
        id: _uuid.v4(),
        workspaceId: activeWorkspaceId,
        url: t.url,
        title: t.title.isNotEmpty ? t.title : t.host,
        isPinned: t.isPinned,
        lastActiveAtMs: now + e.key,
        createdAtMs: now + e.key,
      );
    }).toList();

    if (replaceCurrentWorkspace) {
      for (final old in tabs) {
        if (!old.isPrivate && old.workspaceId == activeWorkspaceId && !old.isPinned) {
          _webHandles.remove(old.id);
          _consoleLogs.remove(old.id);
          if (splitTabId == old.id) splitTabId = null;
        }
      }
      final kept = tabs
          .where((t) => t.isPrivate || t.workspaceId != activeWorkspaceId || t.isPinned)
          .toList();
      tabs = [...kept, ...created];
    } else {
      tabs = [...tabs, ...created];
    }
    activeTabId = created.first.id;
    _enforceMemorySaver();
    notifyListeners();
    unawaited(_persistTabs());
  }

  Future<void> deleteSavedSession(String id) async {
    savedSessions = savedSessions.where((s) => s.id != id).toList();
    notifyListeners();
    await _persistSavedSessions();
    _scheduleAutoSync();
  }

  Future<void> addCustomBang({
    required String trigger,
    required String label,
    required String urlTemplate,
  }) async {
    var trig = trigger.trim().toLowerCase().replaceAll(RegExp(r'\s+'), '');
    if (trig.isEmpty) return;
    if (!trig.startsWith('!')) trig = '!$trig';
    final tmpl = urlTemplate.trim();
    if (!tmpl.startsWith('http://') && !tmpl.startsWith('https://')) return;
    final bang = CustomBang(
      id: _uuid.v4(),
      trigger: trig,
      label: label.trim().isEmpty ? trig : label.trim(),
      urlTemplate: tmpl,
    );
    customBangs = [
      bang,
      ...customBangs.where((b) => b.trigger.toLowerCase() != trig),
    ];
    notifyListeners();
    await _persistCustomBangs();
    _scheduleAutoSync();
  }

  Future<void> deleteCustomBang(String id) async {
    customBangs = customBangs.where((b) => b.id != id).toList();
    notifyListeners();
    await _persistCustomBangs();
    _scheduleAutoSync();
  }

  Future<void> setTopAddressBarMobile(bool on) async {
    if (topAddressBarMobile == on) return;
    topAddressBarMobile = on;
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kTopAddressBar, on);
  }

  Future<int> cycleAutoScrollActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return 0;
    final next = (cur.autoScrollSpeed + 1) % 4;
    await setAutoScrollActive(next);
    return next;
  }

  Future<void> setAutoScrollActive(int speed) async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    final clamped = speed.clamp(0, 3);
    _updateTab(cur.id, (t) => t.copyWith(autoScrollSpeed: clamped));
    await _webHandles[cur.id]?.setAutoScroll(clamped);
  }

  Future<List<GrabbedResource>> extractPageResourcesActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return const [];
    return await _webHandles[cur.id]?.extractPageResources() ?? const [];
  }

  Future<void> clearCurrentSiteDataActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    await _webHandles[cur.id]?.clearCurrentSiteStorage();
    await reloadOrStopActive();
  }

  Future<List<TabHistoryStep>> getTabHistoryActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return const [];
    return await _webHandles[cur.id]?.getTabBackForwardHistory() ?? const [];
  }

  Future<void> goHistoryStepsActive(int steps) async {
    final cur = activeTab;
    if (cur.isStartPage || steps == 0) return;
    await _webHandles[cur.id]?.goToHistoryOffset(steps);
  }

  // ── Phase 8: RSS Feeds, Web Highlights, Private PIN, Focus Mode, Perf & TTS ─
  void recordDiscoveredFeeds(String tabId, List<DiscoveredFeed> feeds) {
    _updateTab(tabId, (t) => t.copyWith(discoveredFeeds: feeds));
  }

  Future<bool> subscribeFeed(String feedUrl, {String title = ''}) async {
    final clean = feedUrl.trim();
    if (!clean.startsWith('http://') && !clean.startsWith('https://')) return false;
    if (feedSubscriptions.any((f) => f.feedUrl.toLowerCase() == clean.toLowerCase())) {
      await refreshAllFeeds();
      return true;
    }
    final parsed = await AurexFeedParser.fetchFeed(clean, fallbackTitle: title);
    final sub = FeedSubscription(
      id: _uuid.v4(),
      title: parsed.feedTitle.isNotEmpty ? parsed.feedTitle : (title.isNotEmpty ? title : clean),
      feedUrl: clean,
      addedAtMs: DateTime.now().millisecondsSinceEpoch,
    );
    feedSubscriptions = [sub, ...feedSubscriptions];
    if (parsed.articles.isNotEmpty) {
      feedArticles = [...parsed.articles, ...feedArticles];
    }
    notifyListeners();
    await _persistFeedSubscriptions();
    _scheduleAutoSync();
    return true;
  }

  Future<void> unsubscribeFeed(String id) async {
    final target = feedSubscriptions.where((f) => f.id == id).toList();
    feedSubscriptions = feedSubscriptions.where((f) => f.id != id).toList();
    if (target.isNotEmpty) {
      final url = target.first.feedUrl;
      feedArticles = feedArticles.where((a) => a.feedUrl != url).toList();
    }
    notifyListeners();
    await _persistFeedSubscriptions();
    _scheduleAutoSync();
  }

  Future<void> refreshAllFeeds() async {
    if (feedsLoading || feedSubscriptions.isEmpty) return;
    feedsLoading = true;
    notifyListeners();
    try {
      final results = await Future.wait(
        feedSubscriptions.map((s) => AurexFeedParser.fetchFeed(s.feedUrl, fallbackTitle: s.title)),
      );
      final combined = <FeedArticle>[];
      for (final r in results) {
        combined.addAll(r.articles);
      }
      feedArticles = combined;
    } finally {
      feedsLoading = false;
      notifyListeners();
    }
  }

  Future<WebHighlight?> highlightSelectionActive(String colorHex) async {
    final cur = activeTab;
    if (cur.isStartPage) return null;
    final text = (await _webHandles[cur.id]?.highlightSelection(colorHex) ?? '').trim();
    if (text.isEmpty) return null;
    final hl = WebHighlight(
      id: _uuid.v4(),
      url: cleanUrlForPrivacy(cur.url),
      host: cur.host,
      pageTitle: cur.title.isNotEmpty ? cur.title : cur.host,
      text: text,
      colorHex: colorHex,
      createdAtMs: DateTime.now().millisecondsSinceEpoch,
    );
    webHighlights = [hl, ...webHighlights].take(250).toList();
    notifyListeners();
    await _persistWebHighlights();
    _scheduleAutoSync();
    return hl;
  }

  Future<void> deleteWebHighlight(String id) async {
    webHighlights = webHighlights.where((h) => h.id != id).toList();
    notifyListeners();
    await _persistWebHighlights();
    _scheduleAutoSync();
  }

  Future<String> _hashPin(String pin) =>
      AurexCrypto.sha256Hex(Uint8List.fromList(utf8.encode('aurex::priv::pin::$pin')));

  Future<void> setPrivatePin(String pin4) async {
    final clean = pin4.trim();
    if (clean.length < 4) return;
    _privatePinHash = await _hashPin(clean);
    _privateUnlocked = true;
    notifyListeners();
    final sp = await _prefs();
    await sp.setString(_kPrivatePinHash, _privatePinHash);
  }

  Future<void> clearPrivatePin() async {
    _privatePinHash = '';
    _privateUnlocked = true;
    notifyListeners();
    final sp = await _prefs();
    await sp.remove(_kPrivatePinHash);
  }

  Future<bool> verifyPrivatePin(String pin4) async {
    if (!hasPrivateLock) return true;
    final candidate = await _hashPin(pin4.trim());
    if (candidate == _privatePinHash) {
      _privateUnlocked = true;
      notifyListeners();
      return true;
    }
    return false;
  }

  void lockPrivateNow() {
    if (!hasPrivateLock) return;
    _privateUnlocked = false;
    notifyListeners();
  }

  void startFocusTimer({required int minutes, String label = 'Deep Focus'}) {
    _focusTimer?.cancel();
    _focusAllowedOnceHosts.clear();
    final total = (minutes.clamp(1, 180)) * 60;
    focusTotalSeconds = total;
    focusRemainingSeconds = total;
    focusLabel = label;
    notifyListeners();
    _focusTimer = Timer.periodic(const Duration(seconds: 1), (t) {
      if (focusRemainingSeconds <= 1) {
        t.cancel();
        focusRemainingSeconds = 0;
        _focusAllowedOnceHosts.clear();
      } else {
        focusRemainingSeconds--;
      }
      notifyListeners();
    });
  }

  void stopFocusTimer() {
    _focusTimer?.cancel();
    _focusTimer = null;
    focusRemainingSeconds = 0;
    focusTotalSeconds = 0;
    _focusAllowedOnceHosts.clear();
    notifyListeners();
  }

  void allowFocusHostOnce(String host) {
    final h = host.trim().toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (h.isEmpty) return;
    _focusAllowedOnceHosts.add(h);
    notifyListeners();
  }

  Future<void> addFocusBlockedHost(String raw) async {
    var d = raw.trim().toLowerCase();
    d = d.replaceFirst(RegExp(r'^https?://'), '').split('/').first.replaceFirst(RegExp(r'^www\.'), '');
    if (d.isEmpty || !d.contains('.')) return;
    focusBlockedHosts = {...focusBlockedHosts, d};
    notifyListeners();
    await _persistFocusBlockedHosts();
    _scheduleAutoSync();
  }

  Future<void> removeFocusBlockedHost(String domain) async {
    focusBlockedHosts = focusBlockedHosts.where((h) => h != domain).toSet();
    notifyListeners();
    await _persistFocusBlockedHosts();
    _scheduleAutoSync();
  }

  Future<String> collectPerfMetricsActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return '{"info": "Open a webpage first"}';
    return await _webHandles[cur.id]?.collectPerfMetrics() ?? '{}';
  }

  Future<bool> speakText(String text, {double rate = 1.0}) async {
    final clean = text.trim();
    if (clean.isEmpty) return false;
    var ok = await NativeBridge.ttsSpeak(clean, rate: rate);
    if (!ok) {
      ok = await _webHandles[activeTab.id]?.speakWebSpeech(clean, rate) ?? false;
    }
    if (ok) {
      isSpeaking = true;
      notifyListeners();
    }
    return ok;
  }

  Future<void> stopSpeaking() async {
    isSpeaking = false;
    notifyListeners();
    await NativeBridge.ttsStop();
    await _webHandles[activeTab.id]?.stopWebSpeech();
  }

  // ── Phase 9: Bionic Reading, Night Filter, Video Controls & Auto-Refresh ──
  Future<void> setNightFilterPreset(NightFilterPreset preset) async {
    if (nightFilterPreset == preset) return;
    nightFilterPreset = preset;
    notifyListeners();
    final sp = await _prefs();
    await sp.setString(_kNightFilter, preset.name);
  }

  Future<void> setStartPageWidgetsEnabled(bool on) async {
    if (startPageWidgetsEnabled == on) return;
    startPageWidgetsEnabled = on;
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kStartWidgets, on);
  }

  Future<bool> toggleBionicReadingActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return false;
    final next = !cur.bionicReading;
    _updateTab(cur.id, (t) => t.copyWith(bionicReading: next));
    await _webHandles[cur.id]?.setBionicReading(next);
    return next;
  }

  Future<int> setVideoSpeedActive(double speed) async {
    final cur = activeTab;
    if (cur.isStartPage) return 0;
    final clamped = speed.clamp(0.5, 3.0);
    _updateTab(cur.id, (t) => t.copyWith(videoSpeed: clamped));
    return await _webHandles[cur.id]?.setVideoSpeed(clamped) ?? 0;
  }

  Future<int> toggleVideoLoopActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return 0;
    final next = !cur.videoLoop;
    _updateTab(cur.id, (t) => t.copyWith(videoLoop: next));
    return await _webHandles[cur.id]?.setVideoLoop(next) ?? 0;
  }

  Future<bool> requestVideoPipActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return false;
    return await _webHandles[cur.id]?.requestVideoPip() ?? false;
  }

  Future<String?> captureVideoFrameActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return null;
    final png = await _webHandles[cur.id]?.captureVideoFramePng();
    if (png == null || png.isEmpty) return null;
    final slug = (cur.host.isNotEmpty ? cur.host : 'video').replaceAll(RegExp(r'[^a-z0-9]'), '_');
    final name = 'aurex_frame_${slug}_${DateTime.now().millisecondsSinceEpoch}.png';
    return NativeBridge.saveFileBytes(fileName: name, bytes: png, mime: 'image/png');
  }

  void _cancelAutoRefresh(String tabId) {
    _autoRefreshTimers.remove(tabId)?.cancel();
    _autoRefreshRemaining.remove(tabId);
  }

  void setAutoRefreshActive(int intervalSeconds) {
    final cur = activeTab;
    if (cur.isStartPage) return;
    _cancelAutoRefresh(cur.id);
    if (intervalSeconds <= 0) {
      _updateTab(cur.id, (t) => t.copyWith(autoRefreshSec: 0));
      return;
    }
    _autoRefreshRemaining[cur.id] = intervalSeconds;
    _updateTab(cur.id, (t) => t.copyWith(autoRefreshSec: intervalSeconds));
    _autoRefreshTimers[cur.id] = Timer.periodic(const Duration(seconds: 1), (timer) {
      if (!tabs.any((t) => t.id == cur.id)) {
        _cancelAutoRefresh(cur.id);
        return;
      }
      final left = (_autoRefreshRemaining[cur.id] ?? intervalSeconds) - 1;
      if (left <= 0) {
        _autoRefreshRemaining[cur.id] = intervalSeconds;
        unawaited(_webHandles[cur.id]?.reload());
      } else {
        _autoRefreshRemaining[cur.id] = left;
      }
      notifyListeners();
    });
  }

  // ── Phase 10: Accent Theme, Color Filters, Design Inspector, Smart Tab Ops & Granular Clear ──
  Future<void> setAccentColorValue(int colorValue) async {
    if (accentColorValue == colorValue) return;
    accentColorValue = colorValue;
    notifyListeners();
    final sp = await _prefs();
    await sp.setInt(_kAccentColor, colorValue);
    _scheduleAutoSync();
  }

  Future<void> setPageColorFilterActive(PageColorFilter filter) async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    _updateTab(cur.id, (t) => t.copyWith(colorFilter: filter));
    await _webHandles[cur.id]?.setPageColorFilter(filter);
  }

  Future<String> extractDesignPaletteActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return '{"colors":[],"fonts":[]}';
    return await _webHandles[cur.id]?.extractDesignPalette() ?? '{"colors":[],"fonts":[]}';
  }

  /// Removes duplicate normal tabs with identical normalized URLs in the active workspace (protects active & pinned tabs).
  int deduplicateWorkspaceTabs() {
    final seenUrls = <String>{};
    final toClose = <String>[];
    final wsTabs = workspaceNormalTabs;

    // First pass: register active & pinned tabs so they are always preserved
    for (final t in wsTabs) {
      if ((t.id == activeTabId || t.isPinned) && !t.isStartPage) {
        seenUrls.add(cleanUrlForPrivacy(t.url).trim().toLowerCase());
      }
    }
    for (final t in wsTabs) {
      if (t.id == activeTabId || t.isPinned || t.isStartPage) continue;
      final norm = cleanUrlForPrivacy(t.url).trim().toLowerCase();
      if (!seenUrls.add(norm)) {
        toClose.add(t.id);
      }
    }
    for (final id in toClose) {
      closeTab(id);
    }
    return toClose.length;
  }

  /// Sorts normal tabs in the active workspace alphabetically by domain (pinned tabs remain at top).
  void sortWorkspaceTabsByDomain() {
    final wsIds = workspaceNormalTabs.map((t) => t.id).toSet();
    final others = tabs.where((t) => !wsIds.contains(t.id)).toList();
    final sorted = List<BrowserTab>.from(workspaceNormalTabs)
      ..sort((a, b) {
        if (a.isPinned != b.isPinned) return a.isPinned ? -1 : 1;
        final ha = a.host.isNotEmpty ? a.host : a.title.toLowerCase();
        final hb = b.host.isNotEmpty ? b.host : b.title.toLowerCase();
        return ha.compareTo(hb);
      });
    tabs = [...others, ...sorted];
    notifyListeners();
    unawaited(_persistTabs());
  }

  Future<void> clearFaviconCache() => FaviconCache.instance.clearAll();

  void clearBlockedLogs() {
    recentBlockedLogs.clear();
    notifyListeners();
  }

  void clearAllConsoleLogs() {
    _consoleLogs.clear();
    notifyListeners();
  }

  // ── Phase 11: Aurex AI, HTML Table Export, Storage CRUD & Open Folder in Tabs ──
  Future<void> saveAiConfig({
    required AiProvider provider,
    required String apiKey,
    required String modelName,
    required String customEndpoint,
  }) async {
    aiProvider = provider;
    aiApiKey = apiKey.trim();
    aiModelName = modelName.trim();
    aiCustomEndpoint = customEndpoint.trim();
    notifyListeners();
    final sp = await _prefs();
    await sp.setString(_kAiProvider, aiProvider.name);
    await sp.setString(_kAiApiKey, aiApiKey);
    await sp.setString(_kAiModel, aiModelName);
    await sp.setString(_kAiEndpoint, aiCustomEndpoint);
  }

  int openBookmarkFolderInTabs(String folder) {
    final matching = bookmarks
        .where((b) => folder == 'All' || b.folder.trim().toLowerCase() == folder.trim().toLowerCase())
        .take(12)
        .toList(growable: false);
    if (matching.isEmpty) return 0;
    for (var i = 0; i < matching.length; i++) {
      openNewTab(url: matching[i].url, switchTo: i == 0);
    }
    return matching.length;
  }

  Future<List<ExtractedTable>> extractHtmlTablesActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return const [];
    return await _webHandles[cur.id]?.extractHtmlTables() ?? const [];
  }

  Future<String> readEditableStorageActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return '{"localStorage":[],"cookies":[]}';
    return await _webHandles[cur.id]?.readEditableStorage() ?? '{"localStorage":[],"cookies":[]}';
  }

  Future<void> setLocalStorageActive(String key, String value) async {
    if (activeTab.isStartPage) return;
    await _webHandles[activeTab.id]?.setLocalStorageItem(key, value);
  }

  Future<void> removeLocalStorageActive(String key) async {
    if (activeTab.isStartPage) return;
    await _webHandles[activeTab.id]?.removeLocalStorageItem(key);
  }

  Future<void> setCookieActive(String key, String value) async {
    if (activeTab.isStartPage) return;
    await _webHandles[activeTab.id]?.setCookieItem(key, value);
  }

  Future<void> deleteCookieActive(String key) async {
    if (activeTab.isStartPage) return;
    await _webHandles[activeTab.id]?.deleteCookieItem(key);
  }

  // ── Phase 12: Page Watcher, Snippets Vault, Outline/SEO, Live CSS & File SHA-256 ──
  Future<WatchedPage?> watchActivePage() async {
    final cur = activeTab;
    if (cur.isStartPage) return null;
    final cleanUrl = cleanUrlForPrivacy(cur.url);
    final existingIdx = watchedPages.indexWhere((w) => w.url.toLowerCase() == cleanUrl.toLowerCase());
    if (existingIdx >= 0) {
      await checkWatchedPage(watchedPages[existingIdx].id);
      return watchedPages[existingIdx];
    }
    final page = WatchedPage(
      id: _uuid.v4(),
      url: cleanUrl,
      title: cur.title.isNotEmpty ? cur.title : cur.host,
      lastCheckedMs: DateTime.now().millisecondsSinceEpoch,
    );
    watchedPages = [page, ...watchedPages].take(40).toList();
    notifyListeners();
    await _persistWatchedPages();
    await checkWatchedPage(page.id);
    _scheduleAutoSync();
    return watchedPages.firstWhere((w) => w.id == page.id, orElse: () => page);
  }

  Future<WatchedPage?> addWatchedUrl(String rawUrl, {String title = ''}) async {
    final clean = resolveOmnibarInput(rawUrl);
    if (!clean.startsWith('http://') && !clean.startsWith('https://')) return null;
    final host = Uri.tryParse(clean)?.host.replaceFirst(RegExp(r'^www\.'), '') ?? clean;
    final page = WatchedPage(
      id: _uuid.v4(),
      url: clean,
      title: title.trim().isNotEmpty ? title.trim() : host,
      lastCheckedMs: DateTime.now().millisecondsSinceEpoch,
    );
    watchedPages = [
      page,
      ...watchedPages.where((w) => w.url.toLowerCase() != clean.toLowerCase()),
    ].take(40).toList();
    notifyListeners();
    await _persistWatchedPages();
    await checkWatchedPage(page.id);
    _scheduleAutoSync();
    return watchedPages.firstWhere((w) => w.id == page.id, orElse: () => page);
  }

  Future<PageWatchCheckResult> checkWatchedPage(String id) async {
    final idx = watchedPages.indexWhere((w) => w.id == id);
    if (idx < 0) return const PageWatchCheckResult(ok: false, error: 'Not found');
    final target = watchedPages[idx];
    final res = await AurexPageWatcher.checkPage(target);
    if (res.ok) {
      final now = DateTime.now().millisecondsSinceEpoch;
      final updated = target.copyWith(
        lastHash: res.hash,
        lastLines: res.lines,
        lastCheckedMs: now,
        hasChanged: res.changed || target.hasChanged,
        diffSummary: res.changed
            ? res.diffSummary
            : (target.hasChanged ? target.diffSummary : res.diffSummary),
      );
      final curIdx = watchedPages.indexWhere((w) => w.id == id);
      if (curIdx >= 0) {
        watchedPages = List<WatchedPage>.from(watchedPages)..[curIdx] = updated;
        notifyListeners();
        await _persistWatchedPages();
      }
    }
    return res;
  }

  Future<int> checkAllWatchedPages() async {
    if (checkingWatchedPages || watchedPages.isEmpty) return 0;
    checkingWatchedPages = true;
    notifyListeners();
    var changedCount = 0;
    try {
      final ids = watchedPages.map((w) => w.id).toList(growable: false);
      for (final id in ids) {
        final r = await checkWatchedPage(id);
        if (r.ok && r.changed) changedCount++;
      }
    } finally {
      checkingWatchedPages = false;
      notifyListeners();
    }
    return changedCount;
  }

  Future<void> markWatchedPageSeen(String id) async {
    final idx = watchedPages.indexWhere((w) => w.id == id);
    if (idx < 0) return;
    watchedPages = List<WatchedPage>.from(watchedPages)
      ..[idx] = watchedPages[idx].copyWith(hasChanged: false, diffSummary: 'Up to date');
    notifyListeners();
    await _persistWatchedPages();
  }

  Future<void> deleteWatchedPage(String id) async {
    watchedPages = watchedPages.where((w) => w.id != id).toList();
    notifyListeners();
    await _persistWatchedPages();
    _scheduleAutoSync();
  }

  Future<void> upsertTextSnippet(TextSnippet snippet) async {
    final idx = textSnippets.indexWhere((s) => s.id == snippet.id);
    if (idx >= 0) {
      textSnippets = List<TextSnippet>.from(textSnippets)..[idx] = snippet;
    } else {
      textSnippets = [snippet, ...textSnippets].take(80).toList();
    }
    notifyListeners();
    await _persistTextSnippets();
    _scheduleAutoSync();
  }

  Future<void> deleteTextSnippet(String id) async {
    textSnippets = textSnippets.where((s) => s.id != id).toList();
    notifyListeners();
    await _persistTextSnippets();
    _scheduleAutoSync();
  }

  Future<bool> injectSnippetActive(String text) async {
    if (activeTab.isStartPage) return false;
    return await _webHandles[activeTab.id]?.injectSnippetText(text) ?? false;
  }

  Future<PageSeoMetadata> extractOutlineAndSeoActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return const PageSeoMetadata();
    return await _webHandles[cur.id]?.extractOutlineAndSeo() ?? const PageSeoMetadata();
  }

  Future<bool> scrollToHeadingActive(int hid) async {
    if (activeTab.isStartPage) return false;
    return await _webHandles[activeTab.id]?.scrollToHeading(hid) ?? false;
  }

  Future<void> applyLiveCssActive(String css) async {
    if (activeTab.isStartPage) return;
    await _webHandles[activeTab.id]?.applyLiveCss(css);
  }

  Future<String?> computeDownloadedFileSha256(String savePath) async {
    if (savePath.trim().isEmpty) return null;
    try {
      final f = File(savePath);
      if (!await f.exists()) return null;
      final bytes = await f.readAsBytes();
      return AurexCrypto.sha256Hex(bytes);
    } catch (_) {
      return null;
    }
  }

  // ── Phase 13: Audio Equalizer/Booster, Security Headers Audit, Layout/Box Debug & Panic Burn ──
  Future<int> applyAudioEqActive({
    int? gainPercent,
    double? bassDb,
    double? midDb,
    double? trebleDb,
  }) async {
    final cur = activeTab;
    if (cur.isStartPage) return 0;
    final g = (gainPercent ?? cur.audioGainPercent).clamp(100, 300);
    final b = (bassDb ?? cur.bassDb).clamp(-12.0, 12.0);
    final m = (midDb ?? cur.midDb).clamp(-12.0, 12.0);
    final t = (trebleDb ?? cur.trebleDb).clamp(-12.0, 12.0);
    _updateTab(
      cur.id,
      (tab) => tab.copyWith(audioGainPercent: g, bassDb: b, midDb: m, trebleDb: t),
    );
    return await _webHandles[cur.id]?.applyAudioEq(
          gainPercent: g,
          bassDb: b,
          midDb: m,
          trebleDb: t,
        ) ??
        0;
  }

  Future<void> resetAudioEqActive() =>
      applyAudioEqActive(gainPercent: 100, bassDb: 0.0, midDb: 0.0, trebleDb: 0.0);

  Future<bool> toggleLayoutOutlineActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return false;
    final next = !cur.layoutOutlineActive;
    _updateTab(cur.id, (t) => t.copyWith(layoutOutlineActive: next));
    await _webHandles[cur.id]?.setLayoutOutline(next);
    return next;
  }

  Future<bool> toggleBoxInspectorActive() async {
    final cur = activeTab;
    if (cur.isStartPage) return false;
    final next = !cur.boxInspectorActive;
    _updateTab(cur.id, (t) => t.copyWith(boxInspectorActive: next));
    await _webHandles[cur.id]?.setBoxModelInspector(next);
    return next;
  }

  Future<SecurityAuditReport> auditActiveSecurityHeaders() {
    final cur = activeTab;
    if (cur.isStartPage) {
      return Future<SecurityAuditReport>.value(
        const SecurityAuditReport(url: '', error: 'Open a webpage first'),
      );
    }
    return AurexSecurityAuditor.auditUrl(cur.url);
  }

  Future<void> panicBurnPrivateSession() async {
    await stopSpeaking();
    closeAllTabs(privateOnly: true);
    if (hasPrivateLock) lockPrivateNow();
    final normal = workspaceNormalTabs;
    if (normal.isNotEmpty) {
      selectTab(normal.first.id);
    } else {
      openNewTab(isPrivate: false);
    }
  }

  Future<String?> captureActiveScreenshot({required bool fullPage}) async {
    final cur = activeTab;
    if (cur.isStartPage) return null;
    final bytes = await _webHandles[cur.id]?.captureScreenshot(fullPage: fullPage);
    if (bytes == null || bytes.isEmpty) return null;
    final slug = (cur.host.isNotEmpty ? cur.host : 'page').replaceAll(RegExp(r'[^a-z0-9]'), '_');
    final stamp = DateTime.now().millisecondsSinceEpoch;
    final fileName = 'aurex_${fullPage ? 'scroll' : 'snap'}_${slug}_$stamp.png';
    return NativeBridge.saveFileBytes(fileName: fileName, bytes: bytes, mime: 'image/png');
  }

  // ── Engine Callbacks ───────────────────────────────────────────────────────
  void onTabStateUpdate(
    String tabId, {
    String? url,
    String? title,
    bool? isLoading,
    double? progress,
    bool? canGoBack,
    bool? canGoForward,
  }) {
    _updateTab(tabId, (t) {
      return t.copyWith(
        url: url,
        title: (title != null && title.trim().isNotEmpty) ? title.trim() : null,
        isLoading: isLoading,
        progress: progress,
        canGoBack: canGoBack,
        canGoForward: canGoForward,
      );
    });
    if (url != null && url.isNotEmpty) {
      final host = Uri.tryParse(url)?.host.toLowerCase().replaceFirst(RegExp(r'^www\.'), '') ?? '';
      if (host.isNotEmpty) unawaited(FaviconCache.instance.ensure(host));
    }
    if (isLoading == false) unawaited(_persistTabs());
  }

  void recordAdBlocked(String tabId, {String blockedUrl = ''}) {
    totalAdsBlocked++;
    final tabMatch = tabs.where((t) => t.id == tabId).toList();
    final pHost = tabMatch.isNotEmpty ? tabMatch.first.host : '';
    final bHost = (Uri.tryParse(blockedUrl)?.host ?? '').toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (bHost.isNotEmpty) {
      recentBlockedLogs.insert(
        0,
        BlockedRequestLog(
          host: bHost,
          pageHost: pHost,
          timestampMs: DateTime.now().millisecondsSinceEpoch,
        ),
      );
      if (recentBlockedLogs.length > 60) recentBlockedLogs.removeLast();
    }
    _updateTab(tabId, (t) => t.copyWith(blockedCount: t.blockedCount + 1));
    if (totalAdsBlocked % 5 == 0) {
      unawaited(_prefs().then((sp) => sp.setInt(_kTotalBlocked, totalAdsBlocked)));
    }
  }

  void recordSniffedMedia(String tabId, SniffedMedia media) {
    _updateTab(tabId, (t) {
      if (t.media.any((m) => m.url == media.url)) return t;
      return t.copyWith(media: [media, ...t.media].take(20).toList(growable: false));
    });
  }

  void recordVisit(String tabId, String url, String title) {
    final tab = tabs.where((t) => t.id == tabId).toList();
    if (tab.isNotEmpty && tab.first.isPrivate) return;
    final cleanUrl = url.trim();
    if (cleanUrl.isEmpty || !cleanUrl.startsWith('http')) return;
    final cleanTitle = title.trim().isNotEmpty ? title.trim() : cleanUrl;
    if (history.isNotEmpty && history.first.url == cleanUrl) {
      if (history.first.title != cleanTitle) {
        history[0] = HistoryEntry(
          id: history.first.id,
          title: cleanTitle,
          url: cleanUrl,
          visitedAtMs: DateTime.now().millisecondsSinceEpoch,
        );
        notifyListeners();
        unawaited(_persistHistory());
      }
      return;
    }
    history = [
      HistoryEntry(
        id: _uuid.v4(),
        title: cleanTitle,
        url: cleanUrl,
        visitedAtMs: DateTime.now().millisecondsSinceEpoch,
      ),
      ...history,
    ].take(300).toList();
    notifyListeners();
    unawaited(_persistHistory());
  }

  // ── Video Watch History & Separate Private Brightness/Volume ───────────────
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
    final filtered = watchHistory.where((w) => w.url != url).toList();
    watchHistory = [
      WatchHistoryItem(
        id: _uuid.v4(),
        url: url,
        title: title.isNotEmpty ? title : 'Video',
        kind: kind,
        positionSec: positionSec,
        durationSec: durationSec,
        watchedAtMs: now,
      ),
      ...filtered,
    ].take(80).toList();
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

  // ── Bookmarks (Folders + Multi-Select + Drag Reorder) & History ────────────
  Future<void> toggleBookmarkForActive({String folder = 'General'}) async {
    final cur = activeTab;
    if (cur.isStartPage) return;
    final idx = bookmarks.indexWhere((b) => b.url.trim().toLowerCase() == cur.url.trim().toLowerCase());
    if (idx >= 0) {
      bookmarks = List<BookmarkItem>.from(bookmarks)..removeAt(idx);
    } else {
      bookmarks = [
        BookmarkItem(
          id: _uuid.v4(),
          title: cur.title.isNotEmpty ? cur.title : cur.host,
          url: cur.url,
          folder: folder,
          showOnStartPage: true,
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
    final clean = folder.trim().isEmpty ? 'General' : folder.trim();
    bookmarks = bookmarks
        .map((b) => ids.contains(b.id) ? b.copyWith(folder: clean) : b)
        .toList();
    notifyListeners();
    await _persistBookmarks();
    _scheduleAutoSync();
  }

  Future<void> reorderBookmarks(int oldIndex, int newIndex) async {
    if (newIndex > oldIndex) newIndex--;
    final list = List<BookmarkItem>.from(bookmarks);
    final moved = list.removeAt(oldIndex);
    list.insert(newIndex, moved);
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

  // ── Multi-Part Chunked Downloads ───────────────────────────────────────────
  Future<DownloadTask> startDownload(String url, {String? suggestedName, int contentLength = -1}) async {
    final fileName = ChunkedDownloader.inferFileName(url, suggestedName);
    final task = DownloadTask(
      id: _uuid.v4(),
      url: url,
      fileName: fileName,
      savePath: '',
      totalBytes: contentLength,
      chunks: contentLength > 0 ? ChunkedDownloader.recommendedChunks(contentLength) : 1,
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
              updated.status == DownloadStatus.paused ||
              updated.status == DownloadStatus.failed) {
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
          if (updated.status == DownloadStatus.completed || updated.status == DownloadStatus.paused) {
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

  // ── Google Drive AXB4 Backup, Restore & Delete ─────────────────────────────
  Map<String, dynamic> _buildBackupSnapshot() => {
        'v': 4,
        'updatedAtMs': DateTime.now().millisecondsSinceEpoch,
        'bookmarks': bookmarks.map((b) => b.toJson()).toList(growable: false),
        'history': history.take(200).map((h) => h.toJson()).toList(growable: false),
        'watchHistory': watchHistory.take(80).map((w) => w.toJson()).toList(growable: false),
        'workspaces': workspaces.map((w) => w.toJson()).toList(growable: false),
        'siteOverrides': siteOverrides.values.map((o) => o.toJson()).toList(growable: false),
        'customBlockHosts': customBlockHosts.toList(growable: false),
        'readingList': readingList.take(50).map((r) => r.toJson()).toList(growable: false),
        'userscripts': userscripts.map((s) => s.toJson()).toList(growable: false),
        'pageNotes': pageNotes.take(150).map((n) => n.toJson()).toList(growable: false),
        'savedSessions': savedSessions.take(40).map((s) => s.toJson()).toList(growable: false),
        'customBangs': customBangs.map((b) => b.toJson()).toList(growable: false),
        'feedSubscriptions': feedSubscriptions.map((f) => f.toJson()).toList(growable: false),
        'webHighlights': webHighlights.take(250).map((h) => h.toJson()).toList(growable: false),
        'focusBlockedHosts': focusBlockedHosts.toList(growable: false),
        'watchedPages': watchedPages.take(40).map((w) => w.toJson()).toList(growable: false),
        'textSnippets': textSnippets.where((s) => !s.isPrivate).take(80).map((s) => s.toJson()).toList(growable: false),
        'prefs': {
          'themeMode': themeMode,
          'accentColorValue': accentColorValue,
          'bgGlow': bgGlow,
          'adBlockEnabled': adBlockEnabled,
          'forceDarkWeb': forceDarkWeb,
          'searchEngine': searchEngine.name,
          'wallpaperPreset': wallpaperPreset.name,
        },
      };

  Future<void> _applyRestoredSnapshot(Map<String, dynamic> snap) async {
    final rawBm = (snap['bookmarks'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawBm.isNotEmpty) {
      final byUrl = <String, BookmarkItem>{};
      for (final b in bookmarks) {
        byUrl[b.url.toLowerCase()] = b;
      }
      for (final m in rawBm) {
        final item = BookmarkItem.fromJson(Map<String, dynamic>.from(m));
        if (item.url.isNotEmpty) byUrl[item.url.toLowerCase()] = item;
      }
      bookmarks = byUrl.values.toList();
      await _persistBookmarks();
    }

    final rawHist = (snap['history'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawHist.isNotEmpty) {
      final seen = history.map((h) => h.url).toSet();
      final merged = List<HistoryEntry>.from(history);
      for (final m in rawHist) {
        final h = HistoryEntry.fromJson(Map<String, dynamic>.from(m));
        if (h.url.isNotEmpty && seen.add(h.url)) merged.add(h);
      }
      merged.sort((a, b) => b.visitedAtMs.compareTo(a.visitedAtMs));
      history = merged.take(300).toList();
      await _persistHistory();
    }

    final rawWatch = (snap['watchHistory'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawWatch.isNotEmpty) {
      final byUrl = <String, WatchHistoryItem>{};
      for (final w in watchHistory) {
        byUrl[w.url] = w;
      }
      for (final m in rawWatch) {
        final w = WatchHistoryItem.fromJson(Map<String, dynamic>.from(m));
        if (w.url.isEmpty) continue;
        final existing = byUrl[w.url];
        if (existing == null || w.watchedAtMs > existing.watchedAtMs) {
          byUrl[w.url] = w;
        }
      }
      watchHistory = byUrl.values.toList()..sort((a, b) => b.watchedAtMs.compareTo(a.watchedAtMs));
      await _persistWatchHistory();
    }

    final rawWs = (snap['workspaces'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawWs.isNotEmpty) {
      final parsed = rawWs.map((m) => BrowserWorkspace.fromJson(Map<String, dynamic>.from(m))).toList();
      if (parsed.isNotEmpty) {
        workspaces = parsed;
        if (!workspaces.any((w) => w.id == activeWorkspaceId)) activeWorkspaceId = workspaces.first.id;
        await _persistWorkspaces();
      }
    }

    final rawOv = (snap['siteOverrides'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawOv.isNotEmpty) {
      for (final m in rawOv) {
        final ov = SiteOverride.fromJson(Map<String, dynamic>.from(m));
        if (ov.host.isNotEmpty && !ov.isEmpty) siteOverrides[ov.host] = ov;
      }
      await _persistSiteOverrides();
    }

    final rawCb = (snap['customBlockHosts'] as List?)?.whereType<String>().toList() ?? const [];
    if (rawCb.isNotEmpty) {
      customBlockHosts = {...customBlockHosts, ...rawCb.map((s) => s.toLowerCase())};
      await _persistCustomBlockHosts();
    }

    final rawRl = (snap['readingList'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawRl.isNotEmpty) {
      final byUrl = <String, ReadingListItem>{};
      for (final r in readingList) {
        byUrl[r.url.toLowerCase()] = r;
      }
      for (final m in rawRl) {
        final item = ReadingListItem.fromJson(Map<String, dynamic>.from(m));
        if (item.url.isNotEmpty) byUrl[item.url.toLowerCase()] = item;
      }
      readingList = byUrl.values.toList()..sort((a, b) => b.savedAtMs.compareTo(a.savedAtMs));
      await _persistReadingList();
    }

    final rawUs = (snap['userscripts'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawUs.isNotEmpty) {
      final byId = <String, AurexUserscript>{};
      for (final s in userscripts) {
        byId[s.id] = s;
      }
      for (final m in rawUs) {
        final s = AurexUserscript.fromJson(Map<String, dynamic>.from(m));
        if (s.id.isNotEmpty) byId[s.id] = s;
      }
      userscripts = byId.values.toList();
      await _persistUserscripts();
    }

    final rawNotes = (snap['pageNotes'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawNotes.isNotEmpty) {
      final byId = <String, PageNote>{};
      for (final n in pageNotes) {
        byId[n.id] = n;
      }
      for (final m in rawNotes) {
        final n = PageNote.fromJson(Map<String, dynamic>.from(m));
        if (n.id.isNotEmpty) byId[n.id] = n;
      }
      pageNotes = byId.values.toList()..sort((a, b) => b.updatedAtMs.compareTo(a.updatedAtMs));
      await _persistPageNotes();
    }

    final rawSess = (snap['savedSessions'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawSess.isNotEmpty) {
      final byId = <String, SavedSession>{};
      for (final s in savedSessions) {
        byId[s.id] = s;
      }
      for (final m in rawSess) {
        final s = SavedSession.fromJson(Map<String, dynamic>.from(m));
        if (s.id.isNotEmpty && s.tabs.isNotEmpty) byId[s.id] = s;
      }
      savedSessions = byId.values.toList()..sort((a, b) => b.savedAtMs.compareTo(a.savedAtMs));
      await _persistSavedSessions();
    }

    final rawBangs = (snap['customBangs'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawBangs.isNotEmpty) {
      final byTrig = <String, CustomBang>{};
      for (final b in customBangs) {
        byTrig[b.trigger.toLowerCase()] = b;
      }
      for (final m in rawBangs) {
        final b = CustomBang.fromJson(Map<String, dynamic>.from(m));
        if (b.trigger.isNotEmpty && b.urlTemplate.isNotEmpty) {
          byTrig[b.trigger.toLowerCase()] = b;
        }
      }
      customBangs = byTrig.values.toList();
      await _persistCustomBangs();
    }

    final rawFeeds = (snap['feedSubscriptions'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawFeeds.isNotEmpty) {
      final byUrl = <String, FeedSubscription>{};
      for (final f in feedSubscriptions) {
        byUrl[f.feedUrl.toLowerCase()] = f;
      }
      for (final m in rawFeeds) {
        final f = FeedSubscription.fromJson(Map<String, dynamic>.from(m));
        if (f.feedUrl.isNotEmpty) byUrl[f.feedUrl.toLowerCase()] = f;
      }
      feedSubscriptions = byUrl.values.toList();
      await _persistFeedSubscriptions();
    }

    final rawHl = (snap['webHighlights'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawHl.isNotEmpty) {
      final byId = <String, WebHighlight>{};
      for (final h in webHighlights) {
        byId[h.id] = h;
      }
      for (final m in rawHl) {
        final h = WebHighlight.fromJson(Map<String, dynamic>.from(m));
        if (h.id.isNotEmpty && h.text.isNotEmpty) byId[h.id] = h;
      }
      webHighlights = byId.values.toList()..sort((a, b) => b.createdAtMs.compareTo(a.createdAtMs));
      await _persistWebHighlights();
    }

    final rawFb = (snap['focusBlockedHosts'] as List?)?.whereType<String>().toList() ?? const [];
    if (rawFb.isNotEmpty) {
      focusBlockedHosts = {...focusBlockedHosts, ...rawFb.map((s) => s.toLowerCase())};
      await _persistFocusBlockedHosts();
    }

    final rawWatchPages = (snap['watchedPages'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawWatchPages.isNotEmpty) {
      final byUrl = <String, WatchedPage>{};
      for (final w in watchedPages) {
        byUrl[w.url.toLowerCase()] = w;
      }
      for (final m in rawWatchPages) {
        final w = WatchedPage.fromJson(Map<String, dynamic>.from(m));
        if (w.url.isNotEmpty) byUrl[w.url.toLowerCase()] = w;
      }
      watchedPages = byUrl.values.toList();
      await _persistWatchedPages();
    }

    final rawSnips = (snap['textSnippets'] as List?)?.whereType<Map>().toList() ?? const [];
    if (rawSnips.isNotEmpty) {
      final byId = <String, TextSnippet>{};
      for (final s in textSnippets) {
        byId[s.id] = s;
      }
      for (final m in rawSnips) {
        final s = TextSnippet.fromJson(Map<String, dynamic>.from(m));
        if (s.id.isNotEmpty && s.content.isNotEmpty) byId[s.id] = s;
      }
      textSnippets = byId.values.toList();
      await _persistTextSnippets();
    }
    notifyListeners();
  }

  void _scheduleAutoSync() {
    if (!drive.isConnected || backupFrequency != BackupFrequency.live) return;
    _syncDebounce?.cancel();
    _syncDebounce = Timer(const Duration(seconds: 2), () {
      unawaited(backupToDrive());
    });
  }

  Future<bool> connectGoogleDrive() async {
    final acc = await drive.signInInteractive();
    if (acc == null) return false;
    syncEmail = acc.email;
    syncDisplayName = (acc.displayName ?? '').trim();
    final sp = await _prefs();
    await sp.setString(_kSyncEmail, syncEmail);
    await sp.setString(_kSyncName, syncDisplayName);
    notifyListeners();
    await restoreFromDrive(force: true);
    await backupToDrive();
    return true;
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
      final key = await AurexCrypto.deriveAccountKey(syncEmail);
      final plain = Uint8List.fromList(utf8.encode(jsonEncode(_buildBackupSnapshot())));
      final sealed = await AurexCrypto.seal(plainBytes: plain, masterKey: key);
      final ok = await drive.uploadBlob(sealed);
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
      final key = await AurexCrypto.deriveAccountKey(syncEmail);
      final plain = await AurexCrypto.open(blob: blob, masterKey: key);
      if (plain == null) return false;
      final decoded = jsonDecode(utf8.decode(plain)) as Map<String, dynamic>;
      await _applyRestoredSnapshot(decoded);
      lastSyncedAtMs = DateTime.now().millisecondsSinceEpoch;
      final sp = await _prefs();
      await sp.setInt(_kLastSyncMs, lastSyncedAtMs);
      return true;
    } catch (_) {
      return false;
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
      notifyListeners();
    }
    return ok;
  }

  Future<Uint8List> exportLocalAxb4Backup() async {
    final key = await AurexCrypto.deriveAccountKey(syncEmail);
    final plain = Uint8List.fromList(utf8.encode(jsonEncode(_buildBackupSnapshot())));
    return AurexCrypto.seal(plainBytes: plain, masterKey: key, isLocalExport: true);
  }

  Future<bool> importLocalAxb4Backup(Uint8List blob) async {
    var key = await AurexCrypto.deriveAccountKey(syncEmail);
    var plain = await AurexCrypto.open(blob: blob, masterKey: key);
    if (plain == null && syncEmail.isNotEmpty) {
      key = await AurexCrypto.deriveAccountKey('local');
      plain = await AurexCrypto.open(blob: blob, masterKey: key);
    }
    if (plain == null) return false;
    final decoded = jsonDecode(utf8.decode(plain)) as Map<String, dynamic>;
    await _applyRestoredSnapshot(decoded);
    return true;
  }

  // ── Settings & Preferences ─────────────────────────────────────────────────
  Future<void> setThemeMode(int mode) async {
    final next = mode.clamp(0, 2);
    if (themeMode == next) return;
    themeMode = next;
    notifyListeners();
    final sp = await _prefs();
    await sp.setInt(_kThemeMode, next);
  }

  Future<void> setBgGlow(double value) async {
    final next = value.clamp(0.0, 1.0);
    if ((bgGlow - next).abs() < 0.001) return;
    bgGlow = next;
    notifyListeners();
    final sp = await _prefs();
    await sp.setDouble(_kBgGlow, next);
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
    for (final handle in _webHandles.values) {
      unawaited(handle.setForceDarkMode(on));
    }
    final sp = await _prefs();
    await sp.setBool(_kForceDark, on);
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

  Future<void> setShowHomeButton(bool on) async {
    showHomeButton = on;
    notifyListeners();
    final sp = await _prefs();
    await sp.setBool(_kShowHomeBtn, on);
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
    final tabMatch = tabs.where((t) => t.id == tabId).toList();
    final pageHost = tabMatch.isNotEmpty ? tabMatch.first.host : '';
    if (!isAdBlockEnabledForHost(pageHost)) return false;
    if (AdBlockEngine.shouldBlockUrl(url, customHosts: customBlockHosts)) {
      recordAdBlocked(tabId, blockedUrl: url);
      return true;
    }
    return false;
  }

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

  Future<void> _persistWorkspaces() async {
    final sp = await _prefs();
    await sp.setString(_kWorkspaces, encodeJsonList(workspaces, (w) => w.toJson()));
    await sp.setString(_kActiveWorkspaceId, activeWorkspaceId);
  }

  Future<void> _persistSiteOverrides() async {
    final sp = await _prefs();
    await sp.setString(_kSiteOverrides, encodeJsonList(siteOverrides.values.toList(), (o) => o.toJson()));
  }

  Future<void> _persistCustomBlockHosts() async {
    final sp = await _prefs();
    await sp.setString(_kCustomBlockHosts, jsonEncode(customBlockHosts.toList()));
  }

  Future<void> _persistReadingList() async {
    final sp = await _prefs();
    await sp.setString(_kReadingList, encodeJsonList(readingList, (r) => r.toJson()));
  }

  Future<void> _persistUserscripts() async {
    final sp = await _prefs();
    await sp.setString(_kUserscripts, encodeJsonList(userscripts, (s) => s.toJson()));
  }

  Future<void> _persistPageNotes() async {
    final sp = await _prefs();
    await sp.setString(_kPageNotes, encodeJsonList(pageNotes, (n) => n.toJson()));
  }

  Future<void> _persistSavedSessions() async {
    final sp = await _prefs();
    await sp.setString(_kSavedSessions, encodeJsonList(savedSessions, (s) => s.toJson()));
  }

  Future<void> _persistCustomBangs() async {
    final sp = await _prefs();
    await sp.setString(_kCustomBangs, encodeJsonList(customBangs, (b) => b.toJson()));
  }

  Future<void> _persistFeedSubscriptions() async {
    final sp = await _prefs();
    await sp.setString(_kFeedSubs, encodeJsonList(feedSubscriptions, (f) => f.toJson()));
  }

  Future<void> _persistWebHighlights() async {
    final sp = await _prefs();
    await sp.setString(_kWebHighlights, encodeJsonList(webHighlights, (h) => h.toJson()));
  }

  Future<void> _persistFocusBlockedHosts() async {
    final sp = await _prefs();
    await sp.setString(_kFocusBlockedHosts, jsonEncode(focusBlockedHosts.toList()));
  }

  Future<void> _persistWatchedPages() async {
    final sp = await _prefs();
    await sp.setString(_kWatchedPages, encodeJsonList(watchedPages, (w) => w.toJson()));
  }

  Future<void> _persistTextSnippets() async {
    final sp = await _prefs();
    await sp.setString(_kTextSnippets, encodeJsonList(textSnippets, (s) => s.toJson()));
  }
}
