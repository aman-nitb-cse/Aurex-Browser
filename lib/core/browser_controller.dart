import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:isolate';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'aurex_blob_store.dart';
import 'aurex_prefs.dart';
import 'bookmark_html.dart';
import 'browser_models.dart';
import 'cloud_backup_service.dart';
import 'download_manager.dart';
import 'native_bridge.dart';
import 'lang_service.dart';
import 'search_suggestions.dart';
import 'extractors/image_extractor.dart';
import 'extractors/universal_extractor.dart';
import 'engines/download_tools_engine.dart';
import 'social_extractor.dart';
import 'sponsor_block.dart';
import 'updater_service.dart';
import 'engines/ad_blocker_engine.dart';
import 'engines/adult_filter_engine.dart';
import 'engines/cookie_guard.dart';
import 'engines/dark_engine.dart';
import 'engines/distraction_engine.dart';
import 'engines/device_auth_engine.dart';
import 'engines/dns_engine.dart';
import 'engines/favicon_engine.dart';
import 'engines/media_url_utils.dart' show isAudioStreamUrl;
import 'engines/json_isolate.dart';
import 'engines/start_wallpaper_engine.dart';
import 'engines/study_tools_engine.dart';
import 'engines/subtitle_engine.dart';
import 'engines/extension_engine.dart';
import 'engines/privacy_engine.dart';

import 'engines/app_log.dart';
import 'engines/aurex_http.dart';
import 'engines/device_caps.dart';
import 'engines/haptics_engine.dart';
import 'engines/central_media_controller.dart';
import 'engines/host_policy.dart';
import 'engines/media_coordinator.dart';
import 'engines/media_tools_engine.dart';
import 'engines/pip_controller.dart';
import 'engines/smart_media_filter.dart';
import 'engines/player_prefs_engine.dart';
import 'engines/player_sync_engine.dart';
import 'engines/video_page_engine.dart';
import 'engines/video_vault_engine.dart';
import 'engines/perf_tools.dart';
import 'engines/personalization_engine.dart';
import 'engines/webview_policy.dart';
import 'engines/webview_scripts.dart';
import '../theme/apple_icons.dart' show clearAppleIconCache;
import '../theme/aurex_theme.dart' show trimGlassCaches;

export 'download_manager.dart';

part 'browser_controller_media.dart';
part 'browser_controller_tools.dart';

enum FullscreenPhase { idle, entering, active, rotating, exiting }

class BrowserController extends ChangeNotifier {
  final AurexDownloadManager downloads = AurexDownloadManager();
  final CloudBackupService cloud = CloudBackupService();
  final CentralMediaController centralMedia = CentralMediaController();
  final SponsorBlockEngine sponsorBlockEngine = SponsorBlockEngine();
  final LangService lang = LangService();
  final SitePrivacyStore sitePrivacyStore = SitePrivacyStore();
  final PrivacyStats privacyStats = PrivacyStats();
  final ExtensionController extensions = ExtensionController();
  final DistractionStore distractions = DistractionStore();
  DistractionSession? distractionSession;

  final List<BrowserTab> tabs = [];
  final List<TabGroup> tabGroups = [];
  final List<SavedSession> savedSessions = [];
  final List<ClosedTab> recentlyClosed = [];
  final List<Bookmark> bookmarks = [];
  final List<Bookmark> privateBookmarks = [];
  final List<String> bookmarkFolders = [];
  final List<HistoryEntry> history = [];
  final List<SearchEngine> customSearchEngines = [];
  final List<CustomFilterList> customFilterLists = [];
  List<NativeFilterListItem> nativeFilterLists = [];
  int nativeFilterRuleCount = 0;
  int nativeFilterHostCount = 0;
  int nativeFilterLastUpdateMs = 0;
  int nativeFilterUpdateDays = 2;
  String nativeFilterEngineType = 'native';
  bool filterListsSyncing = false;
  int dohProviderId = 0; // 0=System, 1=Cloudflare, 2=Quad9, 3=AdGuard, 4=Google, 5=Custom
  String customDohUrl = '';
  final List<OnlineWatchItem> onlineWatchHistory = [];
  final List<OnlineWatchItem> onlineAudioHistory = [];
  final Set<String> favoriteMediaUris = {};
  final List<MediaPlaylist> videoPlaylists = [];
  final List<MediaPlaylist> audioPlaylists = [];
  final List<LocalMediaItem> localVideos = [];
  final List<LocalMediaItem> localAudios = [];
  final Map<String, LocalResumeEntry> localResumeMap = {};
  final Map<String, LocalResumeEntry> localAudioResumeMap = {};
  final Map<String, ({String thumbnailUrl, String pageUrl})> _nativeAudioMetaByUri = {};
  final List<VaultMediaItem> vaultItems = [];
  bool mediaPermGranted = false;
  bool mediaAllFilesAccess = false;
  bool mediaScanning = false;
  bool vaultUnlocked = false;
  bool mediaShowInGallery = true;
  int mediaSortMode = 0; // 0=Recent, 1=Name, 2=Size, 3=Duration
  bool mediaSortAsc = false;
  PlayerPrefsEngine get playerPrefs => PlayerPrefsEngine.instance;
  PipController get pipController => PipController.instance;
  final Map<int, AurexWebViewController> webControllers = {};
  final Map<int, String> _lastSiteProfileSig = {};

  // Per-site overrides & Privacy Stores
  final Set<String> siteDesktopOn = {};
  final Set<String> siteDesktopOff = {};
  final Set<String> siteDarkOn = {};
  final Set<String> siteDarkOff = {};
  final Set<String> siteAdblockOff = {};
  final Set<String> sitePopupsAllowed = {};
  // key: "host|kind" -> 0=Ask, 1=Allow, 2=Block
  final Map<String, int> sitePermissions = {};
  // Per-site text zoom (60..200%)
  final Map<String, int> siteZoomMap = {};
  // Per-site User-Agent preset ('auto', 'chrome_mobile', 'chrome_desktop', 'safari_ios', 'firefox', 'custom')
  final Map<String, String> siteUaPresetMap = {};
  final Map<String, String> siteCustomUaMap = {};
  final List<String> recentSearches = [];
  final Map<String, int> blockedByDomain = {};

  int currentIndex = 0;
  int _nextTabId = 1;
  int _nextGroupId = 1;
  int splitTabId = -1;
  bool splitFocusSecondary = false;
  double splitRatio = 0.5;
  bool lockPrivateTabs = false;
  bool privateUnlocked = false;
  bool tabHibernationEnabled = true;
  TtsState ttsState = TtsState.idle;
  final ValueNotifier<AudioPlayerState> audioStateNotifier = ValueNotifier<AudioPlayerState>(AudioPlayerState.idle);
  AudioPlayerState get audioState => audioStateNotifier.value;
  set audioState(AudioPlayerState v) => audioStateNotifier.value = v;
  InlinePipData? inlinePip;
  int? inlineWebPlayerTabId;
  bool get inInlineWebPlayer => inlineWebPlayerTabId != null;
  final ValueNotifier<FullscreenPhase> fullscreenPhaseNotifier = ValueNotifier<FullscreenPhase>(FullscreenPhase.idle);
  FullscreenPhase get fullscreenPhase => fullscreenPhaseNotifier.value;
  bool inNativeWebFullscreen = false;
  bool get isFullscreenVideoActive =>
      inInlineWebPlayer || inNativeWebFullscreen || fullscreenPhase != FullscreenPhase.idle;
  bool get fullscreenCoverVisible =>
      fullscreenPhase == FullscreenPhase.entering ||
      fullscreenPhase == FullscreenPhase.rotating ||
      fullscreenPhase == FullscreenPhase.exiting;
  final StreamController<Map<String, dynamic>> _windowMetricsController =
      StreamController<Map<String, dynamic>>.broadcast();
  Map<String, dynamic>? _lastWindowMetrics;
  int _fullscreenExitSeq = 0;
  final List<({String msg, String? actionLabel, void Function()? onAction})> _deferredBlockedPopups = [];
  int? webAudioPlayerTabId;
  bool audioPlayerScreenOpen = false;
  BrowserTab? get webAudioPlayerTab {
    final tid = webAudioPlayerTabId;
    if (tid == null) return null;
    for (final t in tabs) {
      if (t.id == tid) return t;
    }
    return null;
  }
  ({String thumbnailUrl, String pageUrl})? nativeAudioMetaFor(String uri) => _nativeAudioMetaByUri[uri];
  int _nextInlinePipId = 1;
  int? webAudioPillTabId;
  bool _webAudioPillCameFromPip = false;
  bool _floatingMediaFromRoute = false;
  int subRouteDepth = 0;
  bool hideFloatingMediaOverlay = false;
  bool get inSubRoute => subRouteDepth > 0;
  BrowserTab? get webAudioPillTab {
    final tid = webAudioPillTabId;
    if (tid == null) return null;
    for (final t in tabs) {
      if (t.id == tid) return t;
    }
    return null;
  }
  bool get webAudioPillCanConvertToPip {
    final t = webAudioPillTab;
    if (t == null) return false;
    return t.mediaState.hasVideo || _webAudioPillCameFromPip;
  }

  // Isolated high-frequency UI notifiers (zero full-BrowserScreen rebuild storms)
  final ValueNotifier<int> themeRevision = ValueNotifier<int>(0);
  final ValueNotifier<({double progress, bool armed, bool triggered})> ptrStateNotifier = ValueNotifier<({double progress, bool armed, bool triggered})>((progress: 0.0, armed: false, triggered: false));
  final ValueNotifier<String?> toastNotifier = ValueNotifier<String?>(null);
  final ValueNotifier<int> blockedRevision = ValueNotifier<int>(0);
  final ValueNotifier<double> loadProgressNotifier = ValueNotifier<double>(1.0);
  final ValueNotifier<bool> barVisibleNotifier = ValueNotifier<bool>(true);
  final ValueNotifier<int> toolbarRevision = ValueNotifier<int>(0);
  final ValueNotifier<int> tabPreviewRevision = ValueNotifier<int>(0);
  final Map<int, Uint8List> _tabSnapshots = {};
  final Map<int, int> _tabSnapshotLastMs = {};
  final Map<int, Future<void>> _tabSnapshotFutures = {};

  Uint8List? tabSnapshotFor(int tabId) => _tabSnapshots[tabId];

  void clearTabSnapshot(int tabId) {
    _tabSnapshots.remove(tabId);
    _tabSnapshotLastMs.remove(tabId);
    _tabSnapshotFutures.remove(tabId);
  }

  Future<void> captureTabSnapshot(
    BrowserTab tab, {
    bool force = false,
    bool allowSurfaceCopy = false,
    int maxWidth = 540,
  }) {
    if (tab.isHome || tab.isSleeping || tab.pageErrorCode != 0 || tab.pageErrorMessage != null) {
      return Future<void>.value();
    }
    final id = tab.id;
    final expectedNavGen = tab.navGen;
    final inFlight = _tabSnapshotFutures[id];
    if (inFlight != null) return inFlight;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (!force) {
      final prev = _tabSnapshotLastMs[id] ?? 0;
      if (now - prev < 900) return Future<void>.value();
    }
    final wv = webControllers[id];
    if (wv == null) return Future<void>.value();
    final future = () async {
      try {
        final bytes = await wv.captureSnapshot(maxWidth: maxWidth, allowSurfaceCopy: allowSurfaceCopy);
        if (bytes == null || bytes.isEmpty) return;
        // Verify the tab still exists, has not navigated away, and (if a surface copy
        // was permitted) is still the active tab so one tab's picture is never saved
        // under another tab's ID.
        final stillMatches = tabs.any(
          (t) => t.id == id && t.navGen == expectedNavGen && !t.isSleeping && !t.isHome,
        );
        if (!stillMatches) return;
        if (allowSurfaceCopy && (tabs.isEmpty || activeTab.id != id)) return;
        _tabSnapshots.remove(id);
        _tabSnapshots[id] = bytes;
        _tabSnapshotLastMs[id] = DateTime.now().millisecondsSinceEpoch;
        while (_tabSnapshots.length > 28) {
          final oldestKey = _tabSnapshots.keys.first;
          if (oldestKey == id) break;
          _tabSnapshots.remove(oldestKey);
          _tabSnapshotLastMs.remove(oldestKey);
        }
        tabPreviewRevision.value++;
      } finally {
        _tabSnapshotFutures.remove(id);
      }
    }();
    _tabSnapshotFutures[id] = future;
    return future;
  }

  /// Ahead-of-time snapshot refresh triggered when scrolling or page load settles,
  /// so tab switching can use the cached snapshot with zero main-thread draw stutter.
  void scheduleIdleSnapshot(BrowserTab tab, {int maxWidth = 540}) {
    if (tab.isHome || tab.isSleeping || tab.pageErrorCode != 0 || tab.pageErrorMessage != null) {
      return;
    }
    if (tabs.isEmpty || activeTab.id != tab.id) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    final prev = _tabSnapshotLastMs[tab.id] ?? 0;
    if (now - prev < 2500) return;
    unawaited(captureTabSnapshot(tab, force: false, allowSurfaceCopy: false, maxWidth: maxWidth));
  }
  final ValueNotifier<int> mediaRevision = ValueNotifier<int>(0);
  final ValueNotifier<int> settingsRevision = ValueNotifier<int>(0);
  final ValueNotifier<int> tabsRevision = ValueNotifier<int>(0);
  final ValueNotifier<({int current, int total})> findMatchNotifier = ValueNotifier<({int current, int total})>((current: 0, total: 0));
  int _lastRunningDlCount = 0;
  int coldStartMs = 0;
  bool mediaDockOpen = false;
  Timer? _saveDebounce;
  Timer? _sessionDebounce;
  Timer? _historyDebounce;
  Timer? _mediaPrefetchTimer;
  String _lastMediaSyncSig = '';
  int themeMode = 0; // 0 = Auto, 1 = Light, 2 = Dark
  int defaultTextZoom = 100;
  bool pureOled = false;
  double glassStrength = 0.55; // 0.0..1.0 (maps to 6-40px iOS 27 blur & frost)
  bool compactUi = false; // 39dp compact rows vs 42dp standard rows
  bool dynamicIsland = true;
  bool systemIslandSupported = false;
  bool supportsLiveUpdates = false;
  bool canPostLiveUpdates = false;
  bool backupSyncBookmarks = true;
  bool backupSyncHistory = true;
  bool backupSyncTabs = true;
  bool backupSyncSettings = true;
  String wallpaperId = 'daybreak';
  String customWallpaperPath = '';
  double wallpaperDim = 0.35;
  double wallpaperBlur = 0.0;
  int wallpaperRev = 0;
  bool mediaLauncherEnabled = false;
  bool customTabsEnabled = true;
  bool instantOpenLinks = true;
  bool autoDismissCookies = true;
  bool isDefaultBrowser = false;
  bool pendingOpenMediaHub = false;
  VideoPlayerLaunchRequest? pendingVideoPlayer;
  bool returnToWebAppOnPlayerClose = false;
  bool pendingOpenAudioPlayer = false;
  int accentColorValue = 0xFF0A84FF;
  bool darkWeb = true;
  DarkWebConfig darkWebConfig = DarkWebConfig.defaults;
  Timer? _darkSaveDebounce;
  bool barTop = false;
  int toolbarRows = 1; // 1 = Single row, 2 = Double row
  int toolbarLeft = 0; // 0..kToolbarMaxItems icons placed left of address pill in single-row mode
  bool floatingSearchFab = false;
  bool autoHideToolbar = true;
  bool pullToRefresh = true;
  bool swipeLinkTabSwitch = true;
  bool showHomeDate = true;
  bool showHomeClock = true;
  bool showHomeSites = true;
  bool showHomeFrequent = true;
  bool showRecent = true;
  bool swipeTabClose = true;
  bool holdTabsNewTab = true;
  bool holdBookmarkList = true;
  bool holdNewTabPrivate = true;
  bool holdMenuSettings = true;
  List<String> toolbarItems = List<String>.from(kDefaultToolbarItems);

  // Live UI Gesture State
  bool get barVisible => barVisibleNotifier.value;
  set barVisible(bool v) { if (barVisibleNotifier.value != v) barVisibleNotifier.value = v; }
  double ptrProgress = 0.0;
  bool ptrArmed = false;
  LinkContextData? linkMenu;

  // Privacy & Features
  int searchEngineIndex = 0;
  bool adblock = true;
  bool popupGuard = true;
  bool stripTrackers = true;
  bool adultFilter = false;
  bool httpsOnly = false;
  bool videoDetect = true;
  bool alwaysBestQuality = false;
  bool wifiOnlyDownloads = false;
  int downloadSpeedLimitKbps = 0;
  int maxDownloadParts = 0;
  int maxConcurrentDownloads = 3;
  int downloadScheduleMode = 0;
  bool sponsorBlock = true;
  bool useAurexPlayer = true;
  bool backgroundPlay = true;
  bool autoPip = true;
  bool inPipMode = false;
  bool inPipEntering = false;
  Timer? _pipEnteringWatchdog;
  bool get isPipChromeHidden => inPipMode || inPipEntering;

  /// Single source of truth for the tab currently mounted inside
  /// `_AppFloatingMediaLayer` (in-app live Mini-PiP OR full-bleed Android System PiP).
  /// `BrowserScreen` always yields `SizedBox.shrink()` for this tab so
  /// `TabWebViewHost(key: GlobalObjectKey(tab))` is NEVER double-mounted.
  int? get overlayHostedTabId {
    if (inPipMode || inPipEntering) {
      if (inlinePip?.isLiveWeb == true) return inlinePip!.liveWebTabId;
      if (inSubRoute) {
        for (final t in tabs) {
          if (!t.isHome && !t.incognito && t.mediaState.hasVideo && t.mediaState.playing) {
            return t.id;
          }
        }
      }
      return null;
    }
    if (hideFloatingMediaOverlay) return null;
    if (inlinePip?.isLiveWeb == true) return inlinePip!.liveWebTabId;
    if (!inInlineWebPlayer && !audioState.active && !ttsState.active && webAudioPillTab != null) {
      return webAudioPillTabId;
    }
    return null;
  }
  SbSkipNotice? sbSkipNotice;
  bool shotCapturing = false;
  bool shotManualMode = false;
  int shotPages = 0;
  int shotMaxPages = 35;
  double shotCoverage = 0.0;
  ShotResultData? completedShot;
  Timer? _sbNoticeTimer;
  bool clearOnExitHistory = false;
  bool clearOnExitCookies = false;
  bool clearOnExitCache = false;
  int totalBlocked = 0;
  int adsBlocked = 0;
  int trackersBlocked = 0;
  int popupsBlocked = 0;
  int adultBlocked = 0;

  // Active Part 2 Overlays
  SslWarningData? sslWarning;
  JsDialogData? jsDialog;
  SitePermRequestData? sitePermRequest;

  // Cloud & Update state
  CloudAccount cloudAccount = CloudAccount.empty;
  bool googleSigningIn = false;
  UpdateInfo? availableUpdate;
  bool autoUpdateCheck = true;
  bool updateChecking = false;
  String updateStatusText = '';
  String translatedUpdateNotes = '';
  String lastCrashSummary = '';
  int cacheSizeBytes = 0;
  String? toastMessage;
  Timer? _toastTimer;
  int _snackSeq = 1;
  final ValueNotifier<SnackMessage?> snackNotifier = ValueNotifier<SnackMessage?>(null);
  InlineSkipEvent? inlineSkipEvent;

  // Part 4 Kotlin BrowserState Parity Preferences
  int tabViewMode = 0; // 0 = Grid, 1 = Vertical List
  bool tabsBottom = false;
  bool quickTabCards = false;
  bool keepBackPageLoaded = true;
  int autoCloseTabsDays = 0; // 0 = Off, 1, 7, 30
  int newTabMode = NewTabModes.startPage; // 0 = Start page, 1 = Search ready, 2 = Custom URL
  String newTabCustomUrl = '';
  bool hapticsEnabled = true;
  int hapticLevel = 3; // 0 = Off, 1 = Light, 2 = Medium, 3 = Strong
  bool reducedMotion = false;
  bool overlayToolbar = true;
  bool openInApps = true;
  bool openInWebApps = true;
  bool networkAware = true;
  bool fingerprintShield = true;
  bool gpcEnabled = true;
  bool dnt = true;
  bool thirdPartyCookies = false;
  int permAutoResetDays = 30;
  bool autoLandscape = true;
  int defaultVideoQuality = 0; // 0 = Auto, 2160/1440/1080/720/480/360
  bool mediaFab = true;
  bool saveOnlineVideoHistory = true;
  bool videoDownload = true;
  double miniPipWidthFrac = 0.0;
  double miniPipPosXFrac = 1.0;
  double miniPipPosYFrac = 1.0;
  int _lastPruneMs = 0;
  List<String> pinnedMenuActions = List<String>.from(MenuAction.defaultPinned);
  final Map<String, Object?> _lastSavedSettings = <String, Object?>{};
  Timer? _blockedCounterDebounce;
  bool _blockedCountersDirty = false;
  bool _routeTransitionPaused = false;

  bool get effectiveAutoPip => backgroundPlay && autoPip;

  bool isHandsOffSite(String? urlOrHost) => HostPolicy.isHandsOffHost(urlOrHost);
  bool isNoCookieReplaySite(String? urlOrHost) => HostPolicy.isNoCookieReplayHost(urlOrHost);
  bool isVerticalSwipeFeed(String? url) => HostPolicy.isVerticalSwipeFeedUrl(url);

  BrowserTab get activeTab {
    if (tabs.isEmpty) {
      tabs.add(BrowserTab(id: _nextTabId++));
      currentIndex = 0;
    }
    if (currentIndex < 0 || currentIndex >= tabs.length) {
      currentIndex = 0;
    }
    return tabs[currentIndex];
  }

  BrowserTab? get splitSecondaryTab =>
      splitTabId < 0 ? null : tabs.cast<BrowserTab?>().firstWhere((t) => t?.id == splitTabId, orElse: () => null);

  bool get splitActive => splitSecondaryTab != null && splitSecondaryTab!.id != activeTab.id;

  BrowserTab get focusedTab => (splitActive && splitFocusSecondary) ? splitSecondaryTab! : activeTab;

  List<SearchEngine> get allSearchEngines => [...kSearchEngines, ...customSearchEngines];

  SearchEngine get searchEngine {
    final all = allSearchEngines;
    return all[searchEngineIndex.clamp(0, all.length - 1)];
  }

  Color get accentColor => Color(accentColorValue);

  ThemeMode get effectiveThemeMode => switch (themeMode) {
        1 => ThemeMode.light,
        2 => ThemeMode.dark,
        _ => ThemeMode.system,
      };

  Future<void> init({String? initialUrl, String? initialShareDownloadUrl, bool initialMediaHub = false}) async {
    final sp = await AurexPrefs.get();
    _bindMediaCoordinator();
    downloads.addListener(_onDownloadsChanged);
    themeMode = sp.getInt('themeMode') ?? 0;
    defaultTextZoom = (sp.getInt('defaultTextZoom') ?? 100).clamp(60, 200);
    final rawZoom = sp.getString('siteZoomMap_v1');
    if (rawZoom != null && rawZoom.isNotEmpty) {
      try {
        final zm = jsonDecode(rawZoom) as Map;
        zm.forEach((k, v) {
          if (k is String && v is num) siteZoomMap[k] = v.toInt().clamp(60, 200);
        });
      } catch (_) {}
    }
    final rawUa = sp.getString('siteUaPresetMap_v1');
    if (rawUa != null && rawUa.isNotEmpty) {
      try {
        final um = jsonDecode(rawUa) as Map;
        um.forEach((k, v) {
          if (k is String && v is String && v.trim().isNotEmpty) siteUaPresetMap[k] = v.trim();
        });
      } catch (_) {}
    }
    final rawCustomUa = sp.getString('siteCustomUaMap_v1');
    if (rawCustomUa != null && rawCustomUa.isNotEmpty) {
      try {
        final cm = jsonDecode(rawCustomUa) as Map;
        cm.forEach((k, v) {
          if (k is String && v is String && v.trim().isNotEmpty) siteCustomUaMap[k] = v.trim();
        });
      } catch (_) {}
    }
    pureOled = sp.getBool('pureOled') ?? false;
    glassStrength = (sp.getDouble('glassStrength') ?? 0.55).clamp(0.0, 1.0);
    compactUi = sp.getBool('compactUi') ?? false;
    dynamicIsland = sp.getBool('dynamicIsland') ?? true;
    backupSyncBookmarks = sp.getBool('backupSyncBookmarks') ?? true;
    backupSyncHistory = sp.getBool('backupSyncHistory') ?? true;
    backupSyncTabs = sp.getBool('backupSyncTabs') ?? true;
    backupSyncSettings = sp.getBool('backupSyncSettings') ?? true;
    wallpaperId = sp.getString('wallpaperId') ?? 'daybreak';
    customWallpaperPath = sp.getString('customWallpaperPath') ?? '';
    wallpaperDim = (sp.getDouble('wallpaperDim') ?? 0.35).clamp(0.0, 0.75);
    wallpaperBlur = (sp.getDouble('wallpaperBlur') ?? 0.0).clamp(0.0, 20.0);
    accentColorValue = sp.getInt('accentColor') ?? 0xFF0A84FF;
    darkWeb = sp.getBool('darkWeb') ?? true;
    final rawDarkCfg = sp.getString('darkWebConfig_v2');
    if (rawDarkCfg != null && rawDarkCfg.isNotEmpty) {
      try {
        final m = jsonDecode(rawDarkCfg);
        if (m is Map) darkWebConfig = DarkWebConfig.fromJson(Map<String, dynamic>.from(m));
      } catch (_) {}
    }
    barTop = sp.getBool('barTop') ?? false;
    toolbarRows = (sp.getInt('toolbarRows') ?? 1).clamp(1, 2);
    toolbarLeft = (sp.getInt('toolbarLeft') ?? 0).clamp(0, kToolbarMaxItems);
    floatingSearchFab = sp.getBool('floatingSearchFab') ?? false;
    autoHideToolbar = sp.getBool('autoHideToolbar') ?? true;
    pullToRefresh = sp.getBool('pullToRefresh') ?? true;
    swipeLinkTabSwitch = sp.getBool('swipeLinkTabSwitch') ?? true;
    showHomeDate = sp.getBool('showHomeDate') ?? true;
    showHomeClock = sp.getBool('showHomeClock') ?? true;
    showHomeSites = sp.getBool('showHomeSites') ?? true;
    showHomeFrequent = sp.getBool('showHomeFrequent') ?? true;
    showRecent = sp.getBool('showRecent') ?? true;
    swipeTabClose = sp.getBool('swipeTabClose') ?? true;
    holdTabsNewTab = sp.getBool('holdTabsNewTab') ?? true;
    holdBookmarkList = sp.getBool('holdBookmarkList') ?? true;
    holdNewTabPrivate = sp.getBool('holdNewTabPrivate') ?? true;
    holdMenuSettings = sp.getBool('holdMenuSettings') ?? true;
    final savedTb = sp.getStringList('toolbarItems');
    if (savedTb != null) {
      toolbarItems = _normalizeToolbarItems(savedTb);
    }
    if (!(sp.getBool('toolbarMigrated_r3') ?? false)) {
      final isPrevDefault = (toolbarLeft == 1 &&
              toolbarItems.length == 3 &&
              toolbarItems[0] == 'back' &&
              toolbarItems[1] == 'tabs' &&
              toolbarItems[2] == 'menu') ||
          (toolbarLeft == 0 &&
              toolbarItems.length == 3 &&
              toolbarItems[0] == 'newtab' &&
              toolbarItems[1] == 'tabs' &&
              toolbarItems[2] == 'download');
      if (isPrevDefault || savedTb == null) {
        toolbarItems = List<String>.from(kDefaultToolbarItems);
        toolbarLeft = 0;
        toolbarRows = 1;
        unawaited(sp.setStringList('toolbarItems', toolbarItems));
        unawaited(sp.setInt('toolbarLeft', toolbarLeft));
        unawaited(sp.setInt('toolbarRows', toolbarRows));
      }
      unawaited(sp.setBool('toolbarMigrated_r3', true));
    }
    searchEngineIndex = sp.getInt('searchEngine') ?? 0;
    dohProviderId = (sp.getInt('dohProviderId') ?? 0).clamp(0, DnsEngine.providers.length - 1);
    customDohUrl = sp.getString('customDohUrl') ?? '';
    final rawEng = sp.getString('customSearchEngines_v1');
    if (rawEng != null && rawEng.isNotEmpty) {
      try {
        for (final e in (jsonDecode(rawEng) as List).whereType<Map>()) {
          final se = SearchEngine.fromJson(Map<String, dynamic>.from(e));
          if (se.searchUrl.startsWith('http')) customSearchEngines.add(se);
        }
      } catch (_) {}
    }
    // customFilterLists & DoH loaded in _runDeferredWarmup(sp)
    adblock = sp.getBool('adblock') ?? true;
    popupGuard = sp.getBool('popupGuard') ?? true;
    stripTrackers = sp.getBool('stripTrackers') ?? true;
    adultFilter = sp.getBool('adultFilter') ?? false;
    httpsOnly = sp.getBool('httpsOnly') ?? false;
    videoDetect = sp.getBool('videoDetect') ?? true;
    alwaysBestQuality = sp.getBool('alwaysBestQuality') ?? false;
    wifiOnlyDownloads = sp.getBool('wifiOnlyDownloads') ?? false;
    downloadSpeedLimitKbps = sp.getInt('downloadSpeedLimitKbps') ?? 0;
    maxDownloadParts = (sp.getInt('maxDownloadParts') ?? 0).clamp(0, 32);
    maxConcurrentDownloads = (sp.getInt('dlMaxConcurrent') ?? 3).clamp(1, 5);
    downloadScheduleMode = (sp.getInt('dlScheduleMode') ?? 0).clamp(0, 2);
    downloads.wifiOnly = wifiOnlyDownloads;
    downloads.speedLimitKbps = downloadSpeedLimitKbps;
    downloads.maxParts = maxDownloadParts;
    downloads.maxConcurrent = maxConcurrentDownloads;
    downloads.scheduleMode = downloadScheduleMode;
    unawaited(NativeBridge.setDynamicIsland(dynamicIsland));
    unawaited(refreshIslandCapabilities());
    sponsorBlock = sp.getBool('sponsorBlock') ?? true;
    useAurexPlayer = sp.getBool('useAurexPlayer') ?? true;
    backgroundPlay = sp.getBool('backgroundPlay') ?? true;
    autoPip = sp.getBool('autoPip') ?? true;
    // Deferred to _runDeferredWarmup() so frame 0 renders instantly with zero disk/IPC stalls
    clearOnExitHistory = sp.getBool('clrExitHist') ?? false;
    clearOnExitCookies = sp.getBool('clrExitCook') ?? false;
    clearOnExitCache = sp.getBool('clrExitCache') ?? false;
    lockPrivateTabs = sp.getBool('lockPrivateTabs') ?? false;
    tabHibernationEnabled = sp.getBool('tabHibernationEnabled') ?? true;
    customTabsEnabled = sp.getBool('customTabsEnabled') ?? true;
    instantOpenLinks = sp.getBool('instantOpenLinks') ?? true;
    autoDismissCookies = sp.getBool('autoDismissCookies') ?? true;
    totalBlocked = sp.getInt('totalBlocked') ?? 0;
    adsBlocked = sp.getInt('adsBlocked') ?? 0;
    trackersBlocked = sp.getInt('trackersBlocked') ?? 0;
    popupsBlocked = sp.getInt('popupsBlocked') ?? 0;
    adultBlocked = sp.getInt('adultBlocked') ?? 0;
    final sumBlocked = adsBlocked + trackersBlocked + popupsBlocked + adultBlocked;
    if (sumBlocked > totalBlocked) totalBlocked = sumBlocked;

    siteDesktopOn.addAll(sp.getStringList('siteDesktopOn') ?? const []);
    siteDesktopOff.addAll(sp.getStringList('siteDesktopOff') ?? const []);
    unawaited(SiteDesktopPrefs.load(sp));
    tabViewMode = (sp.getInt('tabViewMode') ?? 0).clamp(0, 1);
    tabsBottom = sp.getBool('tabsBottom') ?? false;
    quickTabCards = sp.getBool('quickTabCards') ?? false;
    keepBackPageLoaded = sp.getBool('keepBackPageLoaded') ?? true;
    autoCloseTabsDays = sp.getInt('autoCloseTabsDays') ?? 0;
    newTabMode = (sp.getInt('newTabMode') ?? NewTabModes.startPage).clamp(0, 2);
    newTabCustomUrl = sp.getString('newTabCustomUrl') ?? '';
    hapticsEnabled = sp.getBool('hapticsEnabled') ?? true;
    hapticLevel = (sp.getInt('hapticsIntensity') ?? (hapticsEnabled ? 3 : 0)).clamp(0, 3);
    reducedMotion = sp.getBool('reducedMotion') ?? false;
    if (!(sp.getBool('overlayMigrated_r2') ?? false)) {
      overlayToolbar = true;
      toolbarRows = 1;
      autoHideToolbar = true;
      unawaited(sp.setBool('overlayToolbar', true));
      unawaited(sp.setInt('toolbarRows', 1));
      unawaited(sp.setBool('autoHideToolbar', true));
      unawaited(sp.setBool('overlayMigrated_r2', true));
    } else {
      overlayToolbar = sp.getBool('overlayToolbar') ?? true;
    }
    openInApps = sp.getBool('openInApps') ?? true;
    openInWebApps = sp.getBool('openInWebApps') ?? true;
    networkAware = sp.getBool('networkAware') ?? true;
    fingerprintShield = sp.getBool('fpShield') ?? true;
    gpcEnabled = sp.getBool('gpc') ?? true;
    dnt = sp.getBool('dnt') ?? true;
    thirdPartyCookies = sp.getBool('thirdPartyCookies') ?? false;
    permAutoResetDays = sp.getInt('permResetDays') ?? 30;
    autoLandscape = sp.getBool('autoLandscape') ?? true;
    defaultVideoQuality = sp.getInt('defaultVideoQuality') ?? 0;
    mediaFab = sp.getBool('mediaFab') ?? true;
    saveOnlineVideoHistory = sp.getBool('saveOnlineVideoHistory') ?? true;
    videoDownload = sp.getBool('videoDl') ?? true;
    miniPipWidthFrac = (sp.getDouble('miniPipWidthFrac') ?? 0.0).clamp(0.0, 1.0);
    miniPipPosXFrac = (sp.getDouble('miniPipPosXFrac') ?? 1.0).clamp(0.0, 1.0);
    miniPipPosYFrac = (sp.getDouble('miniPipPosYFrac') ?? 1.0).clamp(0.0, 1.0);
    final savedPinnedMenu = sp.getStringList('pinnedMenuActions_v1');
    if (savedPinnedMenu != null) {
      pinnedMenuActions = savedPinnedMenu.where((id) => MenuAction.byId(id) != null).toList();
    }
    if (!(sp.getBool('menuFullCustomMigrated_v1') ?? false)) {
      if (savedPinnedMenu != null) {
        const migrated = ['media_hub', 'downloads', 'bookmark', 'history'];
        final missing = migrated.where((id) => !pinnedMenuActions.contains(id)).toList();
        if (missing.isNotEmpty) {
          pinnedMenuActions = [...missing, ...pinnedMenuActions];
          unawaited(sp.setStringList('pinnedMenuActions_v1', pinnedMenuActions));
        }
      }
      unawaited(sp.setBool('menuFullCustomMigrated_v1', true));
    }
    if (!(sp.getBool('menuDistractionMigrated_v2') ?? false)) {
      if (savedPinnedMenu != null) {
        pinnedMenuActions.remove('distraction');
        final idx = pinnedMenuActions.indexOf('darksite');
        if (idx >= 0) {
          pinnedMenuActions.insert(idx + 1, 'distraction');
        } else {
          pinnedMenuActions.add('distraction');
        }
        unawaited(sp.setStringList('pinnedMenuActions_v1', pinnedMenuActions));
      }
      unawaited(sp.setBool('menuDistractionMigrated_v2', true));
    }
    unawaited(distractions.load(sp));
    HapticsEngine.configure(isEnabled: hapticsEnabled, level: hapticLevel);
    AurexPerfTier.instance.applyReducedMotion(reducedMotion);
    siteDarkOn.addAll(sp.getStringList('siteDarkOn') ?? const []);
    siteDarkOff.addAll(sp.getStringList('siteDarkOff') ?? const []);
    siteAdblockOff.addAll(sp.getStringList('siteAdblockOff') ?? const []);
    sitePopupsAllowed.addAll(sp.getStringList('sitePopupsAllowed') ?? const []);
    recentSearches.addAll(sp.getStringList('recentSearches_v1') ?? const []);

    final rawPerms = sp.getString('sitePermissions_v1');
    if (rawPerms != null && rawPerms.isNotEmpty) {
      try {
        final m = jsonDecode(rawPerms) as Map;
        m.forEach((k, v) {
          if (k is String && v is num) sitePermissions[k] = v.toInt();
        });
      } catch (_) {}
    }
    DnsEngine.instance.configure(dohProviderId, customDohUrl);
    if (dohProviderId != 0) unawaited(NativeBridge.configureDoh(dohProviderId, customDohUrl));
    unawaited(sitePrivacyStore.load(sp));
    unawaited(privacyStats.load(sp).then((_) {
      if (privacyStats.domainCounts.isNotEmpty) {
        privacyStats.domainCounts.forEach((k, v) {
          final cur = blockedByDomain[k] ?? 0;
          if (v > cur) blockedByDomain[k] = v;
        });
        blockedRevision.value++;
      }
    }));
    unawaited(StartWallpaperEngine.instance.load(sp));

    await Future.wait<void>([_loadBookmarks(sp), _loadSession(sp)]);
    unawaited(_syncExitPendingFlag(sp));

    NativeBridge.listenNativeEvents(
      onUrl: (u) => openNewTab(url: u),
      onShareDownloadUrl: handleSharedDownloadUrl,
      onDownloadNotifAction: (act) {
        if (act == 'pause_all') {
          downloads.pauseAll();
        } else if (act == 'resume_all') {
          downloads.resumeAll();
        } else if (act == 'cancel_all') {
          downloads.cancelAllActive();
        } else if (act.startsWith('pause_item:')) {
          final id = int.tryParse(act.substring('pause_item:'.length));
          if (id != null) {
            final idx = downloads.items.indexWhere((i) => i.id == id);
            if (idx >= 0) downloads.pause(downloads.items[idx]);
          }
        } else if (act.startsWith('resume_item:')) {
          final id = int.tryParse(act.substring('resume_item:'.length));
          if (id != null) {
            final idx = downloads.items.indexWhere((i) => i.id == id);
            if (idx >= 0) downloads.resume(downloads.items[idx]);
          }
        } else if (act.startsWith('cancel_item:')) {
          final id = int.tryParse(act.substring('cancel_item:'.length));
          if (id != null) {
            final idx = downloads.items.indexWhere((i) => i.id == id);
            if (idx >= 0) unawaited(downloads.deleteItem(downloads.items[idx]));
          }
        } else if (act == 'network_restored') {
          downloads.onNetworkRestored();
          FaviconEngine.instance.clearFailures();
        }
      },
      onBgMediaAction: (act) {
        // Play/Pause/Toggle/Next/Prev are executed directly in native MainActivity
        // so they work reliably even when Flutter is backgrounded or the screen is off.
        if (act == 'play' || act == 'pause' || act == 'toggle') {
          BrowserTab? target;
          final pipSnap = inlinePip;
          if (pipSnap != null && pipSnap.isLiveWeb && pipSnap.liveWebTabId != null) {
            final idx = tabs.indexWhere((t) => t.id == pipSnap.liveWebTabId);
            if (idx >= 0) target = tabs[idx];
          }
          target ??= webAudioPillTab;
          if (target == null) {
            for (final t in tabs) {
              if (!t.isHome && !t.incognito && t.mediaState.playing) {
                target = t;
                break;
              }
            }
          }
          target ??= activeTab;
          if (!target.isHome && !target.incognito) {
            final wantPlay = act == 'play'
                ? true
                : (act == 'pause' ? false : !target.mediaState.playing);
            _optimisticMediaPlay[target.id] = (
              wantPlaying: wantPlay,
              until: DateTime.now().add(const Duration(milliseconds: 1400)),
            );
            target.mediaState = target.mediaState.copyWith(
              playing: wantPlay,
              userInitiated: wantPlay ? true : target.mediaState.userInitiated,
            );
            mediaRevision.value++;
            _syncAutoplayGuards();
          }
        } else if (act == 'stop') {
          if (webAudioPillTabId != null) {
            closeWebAudioPill(pauseMedia: true);
          } else if (inlinePip != null) {
            closeInlineMiniPip(resumePage: false);
          }
          _lastMediaSyncSig = '';
          NativeBridge.syncMediaPipState(playingVideo: false, autoPip: autoPip, bgNotif: false, title: '', subtitle: '', playing: false);
        }
      },
      onPipEntering: (entering) {
        _pipEnteringWatchdog?.cancel();
        _pipEnteringWatchdog = null;
        if (entering) {
          _pipEnteringWatchdog = Timer(const Duration(milliseconds: 2500), () {
            if (inPipEntering && !inPipMode) {
              inPipEntering = false;
              _bumpTabs();
              notifyListeners();
            }
          });
        }
        if (inPipEntering == entering) return;
        inPipEntering = entering;
        final pipEnter = inlinePip;
        if (entering && pipEnter != null && pipEnter.isLiveWeb && pipEnter.liveWebTabId != null) {
          final tid = pipEnter.liveWebTabId!;
          final wv = webControllers[tid];
          unawaited(wv?.armSeamlessReparent(4500));
          unawaited(wv?.pipCommand('try{if(window.__lqPip){window.__lqPip.enter(true);window.__lqPip.resume&&window.__lqPip.resume();}}catch(e){}'));
        }
        _bumpTabs();
        notifyListeners();
      },
      onPipAction: (action, {playing}) {
        if (action == 'play_pause' && playing != null) {
          PipController.instance.updatePlayback(playing: playing);
        } else if (action == 'audio') {
          if (inlinePip != null) {
            unawaited(handoffInlinePipToAudio());
          } else {
            final wv = webControllers[activeTab.id];
            unawaited(wv?.setPipLowPower(true));
            unawaited(wv?.pipCommand('try{if(window.__lqPip){if(window.__lqPip.enterAudio)window.__lqPip.enterAudio();else if(window.__lqPip.toggleAudio)window.__lqPip.toggleAudio();if(window.__lqPip.resume)window.__lqPip.resume();}}catch(e){}'));
            syncActiveTabPipState(force: true);
          }
        }
      },
      onPipModeChanged: (inPip, {closed = false, audioMode = false}) {
        AppLog.crumb('PiP', 'inPip=$inPip closed=$closed audio=$audioMode');
        _pipEnteringWatchdog?.cancel();
        _pipEnteringWatchdog = null;
        inPipMode = inPip;
        inPipEntering = false;
        if (inPip) {
          final pipCur = inlinePip;
          if (pipCur != null && pipCur.isLiveWeb && pipCur.liveWebTabId != null) {
            final tid = pipCur.liveWebTabId!;
            final wv = webControllers[tid];
            unawaited(wv?.armSeamlessReparent(4500));
            unawaited(wv?.pipCommand('try{if(window.__lqPip){window.__lqPip.enter(true);window.__lqPip.resume&&window.__lqPip.resume();}}catch(e){}'));
          }
        } else {
          if (closed) {
            if (inlinePip != null) {
              closeInlineMiniPip(resumePage: false);
              return;
            }
            final wv = webControllers[activeTab.id];
            if (wv != null) {
              unawaited(wv.pipCommand('try{window.__aurexExplicitUserPause=true;if(window.__lqPip){window.__lqPip.pause&&window.__lqPip.pause();window.__lqPip.exit&&window.__lqPip.exit();}}catch(e){}'));
            }
          } else if (!audioMode) {
            PipController.instance.markTrustWindow();
            if (activeTab.mediaState.playing && activeTab.mediaState.hasVideo) {
              PipController.instance.prefillStablePlayback(activeTab.id);
            }
            if (inlineWebPlayerTabId == null && inlinePip?.isLiveWeb != true) {
              final wv = webControllers[activeTab.id];
              if (wv != null) {
                unawaited(wv.pipCommand('try{if(window.__lqPip)window.__lqPip.exit();}catch(e){}'));
              }
            }
          }
        }
        _bumpTabs();
        notifyListeners();
      },
      onMemoryPressure: (critical) {
        trimMemory(aggressive: critical);
      },
      onOpenMediaHub: () {
        pendingOpenMediaHub = true;
        _bumpTabs();
        notifyListeners();
      },
      onWebAppPlayRequest: (req) {
        unawaited(handleWebAppPlayRequest(req));
      },
      onAudioPlayerState: (m) {
        final prevActive = audioStateNotifier.value.active;
        final next = AudioPlayerState.fromMap(m);
        audioStateNotifier.value = next;
        if (next.hasError && (next.errorUri.startsWith('http://') || next.errorUri.startsWith('https://'))) {
          unawaited(recoverFailedOnlineAudio(next.errorUri));
        }
        if (next.playing && !next.hasError && (next.uri.startsWith('http://') || next.uri.startsWith('https://'))) {
          final meta = _nativeAudioMetaByUri[next.uri];
          if (meta != null && meta.pageUrl.isNotEmpty) {
            _audioRecoveryAttemptMs.remove(meta.pageUrl.split('#').first.trim());
          }
        }
        if (next.active && next.uri.isNotEmpty && next.durationMs >= 10000) {
          final uri = next.uri;
          if (uri.startsWith('http://') || uri.startsWith('https://')) {
            final meta = _nativeAudioMetaByUri[uri];
            if (meta != null && meta.pageUrl.isNotEmpty && next.positionMs >= 5000) {
              _recordOnlineAudio(
                pageUrl: meta.pageUrl,
                title: next.title,
                posSec: next.positionMs / 1000.0,
                durSec: next.durationMs / 1000.0,
                thumbnailUrl: meta.thumbnailUrl,
              );
            }
          } else {
            recordLocalAudioResume(uri, next.positionMs, next.durationMs);
          }
        }
        // Only rebuild the root browser tree when the mini-bar visibility toggles
        if (prevActive != next.active) {
          syncActiveTabPipState(force: true);
          _bumpTabs();
          notifyListeners();
        }
      },
      onCentralMediaState: (m) {
        centralMedia.applyNativeSnapshot(m);
        final snap = centralMedia.current;
        if (snap.isWeb && webAudioPillTab != null) {
          final pill = webAudioPillTab!;
          if (pill.mediaState.playing != snap.isPlaying) {
            pill.mediaState = pill.mediaState.copyWith(playing: snap.isPlaying);
            mediaRevision.value++;
          }
        }
      },
      onExtensionBadge: (extId, text, bgColor) {
        extensions.setBadge(extId, text: text, color: bgColor);
      },
      onTtsState: (m) {
        ttsState = TtsState(
          active: (m['active'] as bool?) ?? false,
          playing: (m['playing'] as bool?) ?? false,
          index: (m['index'] as num?)?.toInt() ?? 0,
          total: (m['total'] as num?)?.toInt() ?? 0,
          speed: (m['speed'] as num?)?.toDouble() ?? 1.0,
          title: (m['title'] as String?) ?? '',
        );
        _bumpTabs();
        notifyListeners();
      },
      onWindowMetricsSettled: (metrics) {
        _lastWindowMetrics = metrics;
        if (!_windowMetricsController.isClosed) {
          _windowMetricsController.add(metrics);
        }
      },
      onNativeFullscreenChanged: (active) {
        if (inNativeWebFullscreen == active) return;
        inNativeWebFullscreen = active;
        debugPrint('[AurexTiming][Fullscreen] native_web_fullscreen active=$active');
        if (!active) {
          flushDeferredBlockedPopups();
        }
        notifyListeners();
      },
    );
    if (initialShareDownloadUrl != null && initialShareDownloadUrl.isNotEmpty) {
      handleSharedDownloadUrl(initialShareDownloadUrl);
    } else if (initialUrl != null && initialUrl.isNotEmpty) {
      openNewTab(url: initialUrl);
    }
    if (initialMediaHub) pendingOpenMediaHub = true;
    _bumpTabs();
    notifyListeners();
    // Defer non-critical engines & history/favicon warmup until after Frame 1 paints
    WidgetsBinding.instance.addPostFrameCallback((_) {
      unawaited(_runDeferredWarmup(sp));
    });
  }

  /// Handles links sent via Android "Share -> Download with Aurex" (`ACTION_SEND`).
  /// Direct file/stream URLs start downloading immediately; webpage/video links open
  /// in a new tab and pre-warm the media extractor so quality selection is instant.
  void handleSharedDownloadUrl(String rawUrl) {
    final url = rawUrl.trim();
    if (url.isEmpty || (!url.startsWith('http://') && !url.startsWith('https://'))) return;
    final ext = DlCategoryClassifier.validExt(url);
    final cat = DlCategoryClassifier.classifyExt(ext);
    final isDirectStream = ext == 'm3u8' || ext == 'mpd';
    final isDirectFile = isDirectStream ||
        cat == DlCategory.video ||
        cat == DlCategory.audio ||
        cat == DlCategory.archive ||
        cat == DlCategory.apk ||
        ext == 'pdf';
    if (isDirectFile) {
      unawaited(downloads.startDownload(
        url: url,
        sourcePageUrl: url,
        isHls: ext == 'm3u8',
        isDash: ext == 'mpd',
        isAudioOnly: cat == DlCategory.audio,
      ));
      notify(t('Download started'));
      return;
    }
    openNewTab(url: url);
    unawaited(SocialMediaExtractor.extractRichForPage(url).catchError((_) => const ExtractedPageMedia()));
    notify('Shared link opened · tap Download when ready');
  }

  /// Armed download ID waiting for a fresh signed URL from its source page.
  int? pendingRefreshDownloadId;

  void armInteractiveLinkRefresh(DownloadItem item) {
    final src = item.sourcePageUrl.trim();
    if (!src.startsWith('http://') && !src.startsWith('https://')) return;
    pendingRefreshDownloadId = item.id;
    openNewTab(url: src);
    notify('Tap download on the page · Aurex will resume automatically');
  }

  bool tryConsumeRefreshCapture(
    String freshUrl, {
    String? cookie,
    String? referer,
    String? userAgent,
  }) {
    final targetId = pendingRefreshDownloadId;
    if (targetId == null) return false;
    final idx = downloads.items.indexWhere((d) => d.id == targetId);
    pendingRefreshDownloadId = null;
    if (idx < 0) return false;
    final item = downloads.items[idx];
    downloads.updateDownloadUrl(
      item,
      freshUrl,
      cookie: cookie,
      referer: referer,
      userAgent: userAgent,
      autoResume: true,
    );
    notify('Link refreshed · resuming ${item.fileName}');
    return true;
  }

  Future<void> _loadBookmarks(SharedPreferences sp) async {
    final raw = await AurexBlobStore.readString('bookmarks_v1', legacyPrefs: sp);
    if (raw != null && raw.isNotEmpty) {
      try {
        final list = jsonDecode(raw) as List;
        bookmarks.addAll(
          list.whereType<Map>().map((m) => Bookmark.fromJson(Map<String, dynamic>.from(m))),
        );
      } catch (_) {}
    }
    final rawPrivBm = await AurexBlobStore.readString('privateBookmarks_v1', legacyPrefs: sp);
    if (rawPrivBm != null && rawPrivBm.isNotEmpty) {
      try {
        final list = jsonDecode(rawPrivBm) as List;
        privateBookmarks.addAll(
          list.whereType<Map>().map((m) => Bookmark.fromJson(Map<String, dynamic>.from(m))),
        );
      } catch (_) {}
    }
    bookmarkFolders.addAll(sp.getStringList('bookmarkFolders_v1') ?? const []);
    if (!(sp.getBool('bmSeeded_v1') ?? false)) {
      sp.setBool('bmSeeded_v1', true);
      if (bookmarks.isEmpty) {
        final now = DateTime.now().millisecondsSinceEpoch;
        bookmarks.addAll([
          Bookmark(url: 'https://www.google.com', title: 'Google', addedAtMs: now),
          Bookmark(url: 'https://m.youtube.com', title: 'YouTube', addedAtMs: now),
          Bookmark(url: 'https://www.wikipedia.org', title: 'Wikipedia', addedAtMs: now),
          Bookmark(url: 'https://github.com', title: 'GitHub', addedAtMs: now),
          Bookmark(url: 'https://www.reddit.com', title: 'Reddit', addedAtMs: now),
          Bookmark(url: 'https://chatgpt.com', title: 'ChatGPT', addedAtMs: now),
        ]);
        unawaited(_persistBookmarks());
      }
    }
  }

  Future<void> _loadHistory(SharedPreferences sp) async {
    final raw = await AurexBlobStore.readString('history_v1', legacyPrefs: sp);
    if (raw != null && raw.isNotEmpty) {
      try {
        final list = await decodeJsonAsync(raw) as List;
        final loaded = list
            .whereType<Map>()
            .map((m) => HistoryEntry.fromJson(Map<String, dynamic>.from(m)))
            .where((h) => h.url.startsWith('http') && !_isErrorPageTitle(h.title))
            .toList();
        history.addAll(loaded);
      } catch (_) {}
    }
  }

  Future<void> _loadSession(SharedPreferences sp) async {
    final raw = await AurexBlobStore.readString('session_v1', legacyPrefs: sp);
    if (raw != null && raw.isNotEmpty) {
      try {
        final o = jsonDecode(raw) as Map<String, dynamic>;
        final gs = (o['groups'] as List?) ?? const [];
        for (final g in gs.whereType<Map>()) {
          final tg = TabGroup.fromJson(Map<String, dynamic>.from(g));
          tabGroups.add(tg);
          if (tg.id >= _nextGroupId) _nextGroupId = tg.id + 1;
        }
        final ts = (o['tabs'] as List?) ?? const [];
        final targetActive = ((o['active'] as num?)?.toInt() ?? 0);
        var idx = 0;
        for (final item in ts.whereType<Map>()) {
          final m = Map<String, dynamic>.from(item);
          final u = (m['url'] as String?) ?? '';
          tabs.add(BrowserTab(
            id: _nextTabId++,
            url: u,
            title: (m['title'] as String?) ?? '',
            customTitle: (m['customTitle'] as String?) ?? '',
            pinned: (m['pinned'] as bool?) ?? false,
            groupId: (m['groupId'] as num?)?.toInt(),
            lastUsedMs: (m['lastUsedMs'] as num?)?.toInt(),
            isSleeping: u.isNotEmpty && idx != targetActive,
          ));
          idx++;
        }
        currentIndex = targetActive.clamp(0, tabs.isEmpty ? 0 : tabs.length - 1);
        if (tabs.isNotEmpty) tabs[currentIndex].isSleeping = false;
      } catch (_) {}
    }
    final rawClosed = await AurexBlobStore.readString('closed_tabs_v1', legacyPrefs: sp);
    if (rawClosed != null && rawClosed.isNotEmpty) {
      try {
        final list = jsonDecode(rawClosed) as List;
        recentlyClosed
          ..clear()
          ..addAll(list.whereType<Map>().map((e) => ClosedTab.fromJson(Map<String, dynamic>.from(e))).where((c) => c.url.isNotEmpty).take(25));
      } catch (_) {}
    }
    if (tabs.isEmpty) {
      tabs.add(BrowserTab(id: _nextTabId++));
      currentIndex = 0;
    }
  }

  Future<void> _syncExitPendingFlag(SharedPreferences sp) async {
    await sp.setBool('clrExitPending', clearOnExitHistory || clearOnExitCookies || clearOnExitCache);
  }

  bool get isAppDarkNow {
    if (themeMode == 1) return false;
    if (themeMode == 2) return true;
    try {
      return WidgetsBinding.instance.platformDispatcher.platformBrightness == Brightness.dark;
    } catch (_) {
      return true;
    }
  }

  bool _disposed = false;
  bool _notifyCoalescePending = false;
  int coalescedNotifyDrops = 0;

  /// Coalesces bursty same-turn notifyListeners() calls into a single notification
  /// within the same microtask/frame so every dependent widget still updates once
  /// without redundant full-tree rebuild cascades.
  @override
  void notifyListeners() {
    if (_disposed) return;
    if (_notifyCoalescePending) {
      coalescedNotifyDrops++;
      return;
    }
    _notifyCoalescePending = true;
    scheduleMicrotask(() {
      _notifyCoalescePending = false;
      if (!_disposed) {
        super.notifyListeners();
      }
    });
  }

  void _bumpSettings() => settingsRevision.value++;
  void _bumpTabs() => tabsRevision.value++;

  void notifyThemeChanged() {
    themeRevision.value++;
    _bumpSettings();
    if (darkWeb && darkWebConfig.schedule == DarkWebSchedule.followApp) {
      refreshDarkEngine();
    }
    notifyListeners();
  }

  /// Public notification hook for UI screens that mutate controller fields directly.
  void notifyChanged() {
    _bumpSettings();
    _bumpTabs();
    notifyListeners();
  }

  void setGlassStrength(double v) {
    final next = v.clamp(0.0, 1.0);
    if ((next - glassStrength).abs() < 0.005) return;
    glassStrength = next;
    unawaited(saveSettings());
    notifyThemeChanged();
  }

  void setCompactUi(bool v) {
    if (compactUi == v) return;
    compactUi = v;
    unawaited(saveSettings());
    notifyThemeChanged();
  }

  void setDynamicIsland(bool v) {
    if (dynamicIsland == v) return;
    dynamicIsland = v;
    unawaited(NativeBridge.setDynamicIsland(v));
    unawaited(saveSettings());
    notifyThemeChanged();
  }

  Future<void> refreshIslandCapabilities() async {
    final s = await NativeBridge.getNotifIslandStatus();
    if (s.isEmpty) return;
    final supported = (s['supportsSystemIsland'] as bool?) ?? false;
    final supportsLive = (s['supportsLiveUpdates'] as bool?) ?? false;
    final canPostLive = (s['canPostLiveUpdates'] as bool?) ?? false;
    if (systemIslandSupported != supported || supportsLiveUpdates != supportsLive || canPostLiveUpdates != canPostLive) {
      systemIslandSupported = supported;
      supportsLiveUpdates = supportsLive;
      canPostLiveUpdates = canPostLive;
      notifyThemeChanged();
    }
  }

  Future<void> saveSettings({bool immediate = false}) async {
    _bumpSettings();
    downloads.wifiOnly = wifiOnlyDownloads;
    downloads.speedLimitKbps = downloadSpeedLimitKbps;
    downloads.maxParts = maxDownloadParts;
    downloads.maxConcurrent = maxConcurrentDownloads.clamp(1, 5);
    downloads.scheduleMode = downloadScheduleMode.clamp(0, 2);
    if (!immediate) {
      _saveDebounce?.cancel();
      _saveDebounce = Timer(const Duration(milliseconds: 500), () => unawaited(_saveSettingsNow()));
      return;
    }
    _saveDebounce?.cancel();
    await _saveSettingsNow();
  }

  Future<void> _saveSettingsNow() async {
    final sp = await AurexPrefs.get();
    final writes = <Future<bool>>[];

    void putInt(String k, int v) {
      if (_lastSavedSettings[k] == v && sp.getInt(k) == v) return;
      _lastSavedSettings[k] = v;
      writes.add(sp.setInt(k, v));
    }

    void putBool(String k, bool v) {
      if (_lastSavedSettings[k] == v && sp.getBool(k) == v) return;
      _lastSavedSettings[k] = v;
      writes.add(sp.setBool(k, v));
    }

    void putDouble(String k, double v) {
      if (_lastSavedSettings[k] == v && sp.getDouble(k) == v) return;
      _lastSavedSettings[k] = v;
      writes.add(sp.setDouble(k, v));
    }

    void putString(String k, String v) {
      if (_lastSavedSettings[k] == v && sp.getString(k) == v) return;
      _lastSavedSettings[k] = v;
      writes.add(sp.setString(k, v));
    }

    void putStringList(String k, List<String> v) {
      final sig = v.join('\u001f');
      if (_lastSavedSettings[k] == sig) return;
      _lastSavedSettings[k] = sig;
      writes.add(sp.setStringList(k, v));
    }

    putInt('themeMode', themeMode);
    putInt('defaultTextZoom', defaultTextZoom);
    putString('siteZoomMap_v1', jsonEncode(siteZoomMap));
    putString('siteUaPresetMap_v1', jsonEncode(siteUaPresetMap));
    putString('siteCustomUaMap_v1', jsonEncode(siteCustomUaMap));
    putBool('pureOled', pureOled);
    putDouble('glassStrength', glassStrength);
    putBool('compactUi', compactUi);
    putBool('dynamicIsland', dynamicIsland);
    putBool('backupSyncBookmarks', backupSyncBookmarks);
    putBool('backupSyncHistory', backupSyncHistory);
    putBool('backupSyncTabs', backupSyncTabs);
    putBool('backupSyncSettings', backupSyncSettings);
    putString('wallpaperId', wallpaperId);
    putString('customWallpaperPath', customWallpaperPath);
    putDouble('wallpaperDim', wallpaperDim);
    putDouble('wallpaperBlur', wallpaperBlur);
    putInt('accentColor', accentColorValue);
    putBool('darkWeb', darkWeb);
    putString('darkWebConfig_v2', jsonEncode(darkWebConfig.toJson()));
    putBool('barTop', barTop);
    putInt('toolbarRows', toolbarRows);
    putInt('toolbarLeft', toolbarLeft);
    putBool('floatingSearchFab', floatingSearchFab);
    putBool('autoHideToolbar', autoHideToolbar);
    putBool('pullToRefresh', pullToRefresh);
    putBool('swipeLinkTabSwitch', swipeLinkTabSwitch);
    putBool('showHomeDate', showHomeDate);
    putBool('showHomeClock', showHomeClock);
    putBool('showHomeSites', showHomeSites);
    putBool('showHomeFrequent', showHomeFrequent);
    putBool('showRecent', showRecent);
    putBool('swipeTabClose', swipeTabClose);
    putBool('holdTabsNewTab', holdTabsNewTab);
    putBool('holdBookmarkList', holdBookmarkList);
    putBool('holdNewTabPrivate', holdNewTabPrivate);
    putBool('holdMenuSettings', holdMenuSettings);
    putStringList('toolbarItems', toolbarItems);
    putInt('searchEngine', searchEngineIndex);
    putInt('dohProviderId', dohProviderId);
    putString('customDohUrl', customDohUrl);
    putString('customSearchEngines_v1', jsonEncode(customSearchEngines.map((e) => e.toJson()).toList()));
    putString('customFilterLists_v1', jsonEncode(customFilterLists.map((e) => e.toJson()).toList()));
    putBool('adblock', adblock);
    putBool('popupGuard', popupGuard);
    putBool('stripTrackers', stripTrackers);
    putBool('adultFilter', adultFilter);
    putBool('httpsOnly', httpsOnly);
    putBool('videoDetect', videoDetect);
    putBool('alwaysBestQuality', alwaysBestQuality);
    putBool('wifiOnlyDownloads', wifiOnlyDownloads);
    putInt('downloadSpeedLimitKbps', downloadSpeedLimitKbps);
    putInt('maxDownloadParts', maxDownloadParts);
    putInt('dlMaxConcurrent', maxConcurrentDownloads);
    putInt('dlScheduleMode', downloadScheduleMode);
    downloads.wifiOnly = wifiOnlyDownloads;
    downloads.speedLimitKbps = downloadSpeedLimitKbps;
    downloads.maxParts = maxDownloadParts;
    downloads.maxConcurrent = maxConcurrentDownloads.clamp(1, 5);
    downloads.scheduleMode = downloadScheduleMode.clamp(0, 2);
    putBool('sponsorBlock', sponsorBlock);
    putBool('useAurexPlayer', useAurexPlayer);
    putBool('backgroundPlay', backgroundPlay);
    putBool('autoPip', autoPip);
    putBool('clrExitHist', clearOnExitHistory);
    putBool('clrExitCook', clearOnExitCookies);
    putBool('clrExitCache', clearOnExitCache);
    putBool('lockPrivateTabs', lockPrivateTabs);
    putBool('tabHibernationEnabled', tabHibernationEnabled);
    putBool('customTabsEnabled', customTabsEnabled);
    putBool('instantOpenLinks', instantOpenLinks);
    putBool('autoDismissCookies', autoDismissCookies);
    putInt('totalBlocked', totalBlocked);
    putInt('adsBlocked', adsBlocked);
    putInt('trackersBlocked', trackersBlocked);
    putInt('popupsBlocked', popupsBlocked);
    putInt('adultBlocked', adultBlocked);
    putStringList('siteDesktopOn', siteDesktopOn.toList());
    putStringList('siteDesktopOff', siteDesktopOff.toList());
    putStringList('siteDarkOn', siteDarkOn.toList());
    putStringList('siteDarkOff', siteDarkOff.toList());
    putStringList('siteAdblockOff', siteAdblockOff.toList());
    putStringList('sitePopupsAllowed', sitePopupsAllowed.toList());
    putStringList('recentSearches_v1', recentSearches.take(30).toList());
    putString('sitePermissions_v1', jsonEncode(sitePermissions));
    putInt('tabViewMode', tabViewMode);
    putBool('tabsBottom', tabsBottom);
    putBool('quickTabCards', quickTabCards);
    putBool('keepBackPageLoaded', keepBackPageLoaded);
    putInt('autoCloseTabsDays', autoCloseTabsDays);
    putInt('newTabMode', newTabMode);
    putString('newTabCustomUrl', newTabCustomUrl);
    putBool('hapticsEnabled', hapticsEnabled);
    putInt('hapticsIntensity', hapticLevel);
    putBool('reducedMotion', reducedMotion);
    putBool('overlayToolbar', overlayToolbar);
    putBool('openInApps', openInApps);
    putBool('openInWebApps', openInWebApps);
    putBool('networkAware', networkAware);
    putBool('fpShield', fingerprintShield);
    putBool('gpc', gpcEnabled);
    putBool('dnt', dnt);
    putBool('thirdPartyCookies', thirdPartyCookies);
    putInt('permResetDays', permAutoResetDays);
    putBool('autoLandscape', autoLandscape);
    putInt('defaultVideoQuality', defaultVideoQuality);
    putBool('mediaFab', mediaFab);
    putBool('saveOnlineVideoHistory', saveOnlineVideoHistory);
    putBool('videoDl', videoDownload);
    putDouble('miniPipWidthFrac', miniPipWidthFrac);
    putDouble('miniPipPosXFrac', miniPipPosXFrac);
    putDouble('miniPipPosYFrac', miniPipPosYFrac);
    putStringList('pinnedMenuActions_v1', pinnedMenuActions);
    if (writes.isNotEmpty) { await Future.wait(writes); }
    await _syncExitPendingFlag(sp);
  }

  void _scheduleBlockedCounterFlush() {
    _blockedCountersDirty = true;
    if (_blockedCounterDebounce != null) return;
    _blockedCounterDebounce = Timer(const Duration(seconds: 30), () {
      _blockedCounterDebounce = null;
      unawaited(_flushBlockedCountersNow());
    });
  }

  Future<void> _flushBlockedCountersNow() async {
    _blockedCounterDebounce?.cancel();
    _blockedCounterDebounce = null;
    if (!_blockedCountersDirty) return;
    _blockedCountersDirty = false;
    final sp = await AurexPrefs.get();
    await Future.wait([
      sp.setInt('totalBlocked', totalBlocked),
      sp.setInt('adsBlocked', adsBlocked),
      sp.setInt('trackersBlocked', trackersBlocked),
      sp.setInt('popupsBlocked', popupsBlocked),
      sp.setInt('adultBlocked', adultBlocked),
    ]);
    _lastSavedSettings['totalBlocked'] = totalBlocked;
    _lastSavedSettings['adsBlocked'] = adsBlocked;
    _lastSavedSettings['trackersBlocked'] = trackersBlocked;
    _lastSavedSettings['popupsBlocked'] = popupsBlocked;
    _lastSavedSettings['adultBlocked'] = adultBlocked;
  }

  Future<void> _persistSession({bool immediate = false}) async {
    if (!immediate) {
      _sessionDebounce?.cancel();
      _sessionDebounce = Timer(const Duration(milliseconds: 500), () => unawaited(_persistSessionNow()));
      return;
    }
    _sessionDebounce?.cancel();
    await _persistSessionNow();
  }

  Future<void> _persistSessionNow() async {
    final normalTabs = tabs.where((t) => !t.incognito).toList();
    final activeObj = activeTab;
    final activeIdx = normalTabs.indexOf(activeObj).clamp(0, normalTabs.isEmpty ? 0 : normalTabs.length - 1);
    final payload = {
      'active': activeIdx,
      'groups': tabGroups.map((g) => g.toJson()).toList(),
      'tabs': normalTabs
          .map((t) => {
                'url': t.url,
                'title': t.title,
                if (t.customTitle.isNotEmpty) 'customTitle': t.customTitle,
                'pinned': t.pinned,
                'lastUsedMs': t.lastUsedMs,
                if (t.groupId != null) 'groupId': t.groupId,
              })
          .toList(),
    };
    await Future.wait([
      AurexBlobStore.writeString('session_v1', jsonEncode(payload)),
      AurexBlobStore.writeString('closed_tabs_v1', jsonEncode(recentlyClosed.take(25).map((c) => c.toJson()).toList())),
    ]);
  }

  Future<void> _persistBookmarks() async {
    final sp = await AurexPrefs.get();
    await Future.wait([
      AurexBlobStore.writeString('bookmarks_v1', jsonEncode(bookmarks.map((b) => b.toJson()).toList())),
      AurexBlobStore.writeString('privateBookmarks_v1', jsonEncode(privateBookmarks.map((b) => b.toJson()).toList())),
      sp.setStringList('bookmarkFolders_v1', bookmarkFolders),
    ]);
  }

  Future<void> _persistHistory({bool immediate = false}) async {
    if (!immediate) { _historyDebounce?.cancel(); _historyDebounce = Timer(const Duration(milliseconds: 2500), () => unawaited(_persistHistoryNow())); return; }
    _historyDebounce?.cancel();
    _mediaPrefetchTimer?.cancel();
    await _persistHistoryNow();
  }
  Future<void> _persistHistoryNow() async {
    await AurexBlobStore.writeString('history_v1', jsonEncode(history.take(300).map((h) => h.toJson()).toList()));
  }

  void _onDownloadsChanged() {
    final running = downloads.items.where((d) => d.status == DlStatus.running).length;
    if (running != _lastRunningDlCount) {
      _lastRunningDlCount = running;
      notifyListeners();
    }
  }

  void setFullscreenPhase(FullscreenPhase next, {String reason = ''}) {
    if (fullscreenPhaseNotifier.value == next) return;
    final prev = fullscreenPhaseNotifier.value;
    fullscreenPhaseNotifier.value = next;
    debugPrint('[AurexTiming][Fullscreen] phase ${prev.name}->${next.name} reason=$reason');
    if (next == FullscreenPhase.idle) {
      flushDeferredBlockedPopups();
    }
  }

  Future<void> waitNextFrame() {
    final c = Completer<void>();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!c.isCompleted) c.complete();
    });
    WidgetsBinding.instance.scheduleFrame();
    return c.future;
  }

  Future<void> waitForFullscreenSettled({
    bool? wantLandscape,
    bool? wantImmersive,
  }) async {
    bool matches(Map<String, dynamic> m) {
      final land = (m['landscape'] as bool?) ?? false;
      final imm = (m['immersive'] as bool?) ?? false;
      if (wantLandscape != null && land != wantLandscape) return false;
      if (wantImmersive != null && imm != wantImmersive) return false;
      return true;
    }
    final completer = Completer<void>();
    StreamSubscription<Map<String, dynamic>>? sub;
    Timer? safetyGuard;
    sub = _windowMetricsController.stream.listen((m) {
      if (matches(m) && !completer.isCompleted) {
        completer.complete();
      }
    });
    safetyGuard = Timer(const Duration(milliseconds: 900), () {
      if (!completer.isCompleted) {
        debugPrint('[AurexTiming][Fullscreen] metrics_wait_fallback wantLand=$wantLandscape wantImm=$wantImmersive last=$_lastWindowMetrics');
        completer.complete();
      }
    });
    try {
      await completer.future;
    } finally {
      safetyGuard.cancel();
      await sub.cancel();
    }
  }

  /// Waits for the WebView DOM and Blink compositor to confirm that PiP
  /// isolation CSS (`__lqPipStyle`) is removed, the viewport matches
  /// [wantLandscape], and two `requestAnimationFrame` paint ticks have
  /// completed in the new layout. Bounded by [timeout] as a safety fallback.
  Future<bool> waitForWebViewLayoutPainted(
    int? tabId, {
    required bool wantLandscape,
    Duration timeout = const Duration(milliseconds: 700),
  }) async {
    if (tabId == null) return true;
    final wv = webControllers[tabId];
    if (wv == null) return true;
    final token = DateTime.now().microsecondsSinceEpoch & 0x7fffffff;
    final sw = Stopwatch()..start();
    bool rafArmed = false;
    while (sw.elapsed < timeout) {
      if (inInlineWebPlayer) return false;
      final res = await wv.pipCommand(
        '(function(){try{'
        'var pipOff=!window.__lqPipOn&&!document.getElementById("__lqPipStyle");'
        'var w=window.innerWidth||0,h=window.innerHeight||0;'
        'var orientOk=w>0&&h>0&&(${wantLandscape ? 'w>h' : 'h>=w'});'
        'if(!pipOff||!orientOk)return "0";'
        'if(window.__aurexLayoutToken===$token)return window.__aurexLayoutDone?"2":"1";'
        'window.__aurexLayoutToken=$token;window.__aurexLayoutDone=false;'
        'requestAnimationFrame(function(){requestAnimationFrame(function(){if(window.__aurexLayoutToken===$token)window.__aurexLayoutDone=true;});});'
        'return "1";'
        '}catch(e){return "2";}})()',
      );
      final clean = res?.replaceAll('"', '').trim() ?? '2';
      if (clean == '2') return true;
      if (clean == '1') rafArmed = true;
      await waitNextFrame();
    }
    debugPrint('[AurexTiming][Fullscreen] webview_layout_fallback tab=$tabId wantLand=$wantLandscape rafArmed=$rafArmed');
    return false;
  }

  Future<void> finishFullscreenExit({
    int? tabId,
    required bool wasLandscape,
    Stopwatch? timingWatch,
  }) async {
    final seq = ++_fullscreenExitSeq;
    setFullscreenPhase(FullscreenPhase.exiting, reason: 'finish_exit_start');
    await NativeBridge.setPlayerOrientationPolicy(false);
    await SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
    await NativeBridge.setImmersiveSystemBars(false);
    await SystemChrome.setPreferredOrientations(const [DeviceOrientation.portraitUp]);
    await waitForFullscreenSettled(
      wantLandscape: false,
      wantImmersive: false,
    );
    if (seq != _fullscreenExitSeq || inInlineWebPlayer) return;
    final webLayoutReady = await waitForWebViewLayoutPainted(
      tabId,
      wantLandscape: false,
    );
    if (seq != _fullscreenExitSeq || inInlineWebPlayer) return;
    await waitNextFrame();
    await waitNextFrame();
    if (seq != _fullscreenExitSeq || inInlineWebPlayer) return;
    if (!MediaCoordinator.instance.isOwner(MediaOwner.playerVideo)) {
      await SystemChrome.setPreferredOrientations(const []);
    }
    debugPrint('[AurexTiming][Fullscreen] exit_revealed=${timingWatch?.elapsedMilliseconds ?? -1}ms wasLand=$wasLandscape webLayoutReady=$webLayoutReady');
    setFullscreenPhase(FullscreenPhase.idle, reason: 'exit_settled');
  }

  void notifyBlockedPopup(String msg, {String? actionLabel, void Function()? onAction}) {
    if (isFullscreenVideoActive) {
      _deferredBlockedPopups.removeWhere((e) => e.msg == msg);
      _deferredBlockedPopups.add((msg: msg, actionLabel: actionLabel, onAction: onAction));
      debugPrint('[AurexTiming][PopupToast] deferred_during_fullscreen count=${_deferredBlockedPopups.length} msg=$msg');
      return;
    }
    notify(msg, actionLabel: actionLabel, onAction: onAction);
  }

  void flushDeferredBlockedPopups() {
    if (isFullscreenVideoActive || _deferredBlockedPopups.isEmpty) return;
    final latest = _deferredBlockedPopups.last;
    _deferredBlockedPopups.clear();
    debugPrint('[AurexTiming][PopupToast] flushed_after_fullscreen msg=${latest.msg}');
    notify(latest.msg, actionLabel: latest.actionLabel, onAction: latest.onAction);
  }

  void notify(String msg, {String? actionLabel, void Function()? onAction}) {
    toastMessage = msg;
    toastNotifier.value = msg;
    snackNotifier.value = SnackMessage(
      id: _snackSeq++,
      text: msg,
      actionLabel: actionLabel,
      onAction: onAction,
    );
    _toastTimer?.cancel();
    _toastTimer = Timer(Duration(milliseconds: actionLabel != null ? 3400 : 2100), () {
      toastMessage = null;
      toastNotifier.value = null;
      snackNotifier.value = null;
    });
  }

  void dismissToast() {
    _toastTimer?.cancel();
    _toastTimer = null;
    toastMessage = null;
    toastNotifier.value = null;
    snackNotifier.value = null;
  }

  void updateTabProgress(BrowserTab tab, double prog) {
    final prevProg = tab.progress;
    if ((prog - prevProg).abs() < 0.03 && prog > 0.12 && prog < 0.99) return;
    final prevLoading = prevProg < 0.99;
    final nextLoading = prog < 0.99;
    tab.progress = prog;
    // Inject SponsorBlock as early as 20% / 50% / 80% progress right after Chromium commits
    // the new DOM so segment colors appear the moment the player mounts.
    if (sponsorBlockEngine.enabled &&
        ((prevProg < 0.20 && prog >= 0.20) || (prevProg < 0.50 && prog >= 0.50) || (prevProg < 0.80 && prog >= 0.80))) {
      final u = tab.url;
      if (SponsorBlockEngine.extractYoutubeVideoId(u) != null) {
        prefetchSponsorBlockIfYoutube(tab, onlyIfMissing: prevProg >= 0.20);
      } else if (u.contains('youtube.com') || u.contains('youtu.be')) {
        sponsorBlockEngine.prewarmConnection();
      }
    }
    if (tab.id == focusedTab.id) {
      loadProgressNotifier.value = prog;
    }
    if (prevLoading != nextLoading) {
      toolbarRevision.value++;
    }
  }

  String normalizeInput(String raw) {
    final s = raw.trim();
    if (s.isEmpty) return '';
    if (s.startsWith('http://') || s.startsWith('https://')) return s;
    final hasSpace = s.contains(' ');
    final looksLikeDomain = !hasSpace && s.contains('.') && !s.startsWith('.') && !s.endsWith('.');
    if (looksLikeDomain || s.startsWith('localhost')) {
      return 'https://$s';
    }
    return searchEngine.buildSearchUrl(s);
  }

  bool isDesktopFor(BrowserTab tab) {
    if (tab.incognito && tab.privateDesktopOverride != null) return tab.privateDesktopOverride!;
    final h = hostOfUrl(tab.url);
    final pref = SiteDesktopPrefs.get(tab.url);
    if (pref != null) return pref;
    if (h.isNotEmpty && siteDesktopOn.contains(h)) return true;
    if (h.isNotEmpty && siteDesktopOff.contains(h)) return false;
    return false;
  }

  DarkSiteRule? darkSiteRuleFor(BrowserTab tab) {
    if (tab.incognito && tab.privateDarkRule != null) return tab.privateDarkRule;
    final key = DarkEngine.hostKey(hostOfUrl(tab.url));
    if (key.isEmpty) return null;
    return darkWebConfig.siteRules[key];
  }

  bool isDarkWebFor(BrowserTab tab) {
    if (tab.incognito) {
      final pr = tab.privateDarkRule;
      if (pr?.mode != null) return pr!.mode != DarkWebMode.off;
      if (tab.privateDarkOverride != null) return tab.privateDarkOverride!;
    } else {
      final rawH = hostOfUrl(tab.url);
      final key = DarkEngine.hostKey(rawH);
      final rule = key.isNotEmpty ? darkWebConfig.siteRules[key] : null;
      if (rule?.mode != null) return rule!.mode != DarkWebMode.off;
      if (rawH.isNotEmpty && siteDarkOn.contains(rawH)) return true;
      if (rawH.isNotEmpty && siteDarkOff.contains(rawH)) return false;
    }
    if (!darkWeb || darkWebConfig.mode == DarkWebMode.off) return false;
    return darkWebConfig.isScheduledActiveNow(appIsDark: isAppDarkNow);
  }

  DarkWebMode effectiveDarkModeFor(BrowserTab tab) {
    if (!isDarkWebFor(tab)) return DarkWebMode.off;
    final rule = darkSiteRuleFor(tab);
    return rule?.mode ?? darkWebConfig.mode;
  }

  DarkWebPreset effectiveDarkPresetFor(BrowserTab tab) =>
      DarkEngine.effectivePresetFor(hostOfUrl(tab.url), darkWebConfig, siteOverride: darkSiteRuleFor(tab));

  String darkConfigJsonForTab(BrowserTab tab) => DarkEngine.buildConfigJson(
        hostOfUrl(tab.url),
        darkEnabled: isDarkWebFor(tab),
        config: darkWebConfig,
        siteOverride: darkSiteRuleFor(tab),
      );

  int darkBgArgbForTab(BrowserTab tab) => effectiveDarkPresetFor(tab).bgArgb;

  bool isAdblockForHost(String host) {
    if (!adblock) return false;
    return host.isEmpty || !siteAdblockOff.contains(host);
  }

  void attachWebController(BrowserTab tab, AurexWebViewController ctrl) {
    webControllers[tab.id]?.dispose();
    webControllers[tab.id] = ctrl;
    _lastSiteProfileSig.remove(tab.id);
    _autoplayGuardState.remove(tab.id);
    _syncAutoplayGuards();
  }

  void loadInTab(BrowserTab tab, String input) {
    final trimmed = input.trim();
    if (trimmed.isEmpty) return;
    if (!tab.incognito && !trimmed.startsWith('http://') && !trimmed.startsWith('https://') && !trimmed.contains('.')) {
      recentSearches.removeWhere((r) => r.toLowerCase() == trimmed.toLowerCase());
      recentSearches.insert(0, trimmed);
      if (recentSearches.length > 30) recentSearches.removeLast();
      unawaited(saveSettings());
    }
    var url = normalizeInput(trimmed);
    if (url.isEmpty) return;
    if (stripTrackers) {
      url = PrivacyUrlSanitizer.unwrapBounceRedirect(url);
      final cleaned = AdBlockerEngine.stripTrackingParams(url);
      if (cleaned != null) url = cleaned;
    }
    if (adultFilter) {
      if (AdultFilterEngine.instance.matches(url)) {
        showAdultBlockedScreen(tab, hostOfUrl(url), url);
        return;
      }
      final safe = AdultFilterEngine.safeSearchUrl(url);
      if (safe != null) url = safe;
    }
    tab.adultBlockedUrl = null;
    tab.adultBlockedHost = null;
    final upgraded = WebViewPolicy.maybeUpgradeToHttps(url, httpsOnly: httpsOnly);
    if (upgraded != null) url = upgraded;
    if (!tab.isHome && !tab.incognito && tab.mediaState.playing && hostOfUrl(url) != hostOfUrl(tab.url)) {
      if (canAutoMiniPip(tab)) {
        openLiveWebMiniPip(tab, switchTab: false, fromRoute: false);
        openNewTab(url: url, incognito: tab.incognito, select: true);
        return;
      } else if (canAutoAudioPill(tab)) {
        openWebAudioPill(tab, fromRoute: false);
        openNewTab(url: url, incognito: tab.incognito, select: true);
        return;
      }
    }
    tab.navGen++;
    tab.isSleeping = false;
    tab.pageErrorMessage = null;
    tab.pageErrorCode = 0;
    clearTabSnapshot(tab.id);
    tab.url = url;
    if (tab.title.isEmpty) tab.title = hostOfUrl(url);
    tab.progress = 0.1;
    if (distractionSession?.tabId == tab.id) {
      finishDistractionMode(silent: true);
    }
    tab.detectedStreams.clear();
    tab.ytCapturedStreams.clear();
    tab.mediaState = PageMediaState.empty;
    tab.pipVideoState = 0;
    if (tab.id == activeTab.id) {
      syncActiveTabPipState(force: true);
    }
    _bumpTabs();
    notifyListeners();
    prefetchSponsorBlockIfYoutube(tab);
    webControllers[tab.id]?.loadUrl(url);
    if (!tab.incognito) unawaited(_persistSession());
  }


  static bool isBrowseFeedPage(String url) {
    if (url.isEmpty) return false;
    final u = Uri.tryParse(url);
    if (u == null) return false;
    final host = u.host.toLowerCase();
    if (host == 'music.youtube.com') return false;
    if (host != 'youtube.com' && host != 'm.youtube.com' && host != 'www.youtube.com' && !host.endsWith('.youtube.com')) {
      return false;
    }
    final p = u.path.toLowerCase();
    return !(p.startsWith('/watch') || p.startsWith('/shorts') || p.startsWith('/live') || p.startsWith('/embed') || p.startsWith('/clip'));
  }

  bool get canEnterSystemPipNow {
    if (!effectiveAutoPip || audioState.active) return false;
    if (inlinePip?.isLiveWeb == true) {
      final tid = inlinePip!.liveWebTabId;
      final idx = tabs.indexWhere((t) => t.id == tid);
      if (idx < 0) return false;
      final pipTab = tabs[idx];
      if (pipTab.incognito || pipTab.isHome || isBrowseFeedPage(pipTab.url)) return false;
      return (pipTab.mediaState.playing && pipTab.mediaState.hasVideo) || PipController.instance.snapshot.playing;
    }
    final t = activeTab;
    if (t.isHome || t.incognito || isBrowseFeedPage(t.url)) return false;
    return t.mediaState.playing && t.mediaState.hasVideo;
  }

  void syncActiveTabPipState({bool force = false}) {
    BrowserTab? livePipTab;
    if (inlinePip?.isLiveWeb == true) {
      final tid = inlinePip!.liveWebTabId;
      final idx = tabs.indexWhere((t) => t.id == tid);
      if (idx >= 0) livePipTab = tabs[idx];
    }
    final audioPillTab = webAudioPillTab;
    final bool activeTabPlaying = !activeTab.isHome && !activeTab.incognito && activeTab.mediaState.playing;
    BrowserTab? playingBgTab;
    if (livePipTab == null && audioPillTab == null && !activeTabPlaying && !activeTab.mediaState.hasActiveMedia) {
      for (final t in tabs) {
        if (!t.isHome && !t.incognito && t.mediaState.playing) {
          playingBgTab = t;
          break;
        }
      }
    }
    // If the currently visible tab is actively playing media, always prefer it over any stale background tab.
    final target = livePipTab ?? (activeTabPlaying ? activeTab : (audioPillTab ?? playingBgTab ?? activeTab));
    final hasLiveMiniPip = livePipTab != null && !livePipTab.isHome && !livePipTab.incognito && !isBrowseFeedPage(livePipTab.url);
    final eligible = !audioState.active && !target.isHome && !target.incognito && !isBrowseFeedPage(target.url);
    final st = target.mediaState;
    // When explicitly in Audio Pill mode (no live Mini-PiP), keep pressing Home as background audio — never force System PiP.
    final inExplicitAudioPill = audioPillTab != null && !hasLiveMiniPip && target.id == audioPillTab.id;
    // System PiP is ONLY allowed when either a live Mini-PiP is visible OR the currently visible activeTab itself has a visibly rendered playing video.
    final bool visibleVideoOnActive = target.id == activeTab.id && st.playing && st.hasVideo;
    final playingVideo = eligible && !inExplicitAudioPill && (visibleVideoOnActive || (hasLiveMiniPip && PipController.instance.snapshot.playing));
    final playing = eligible && (st.playing || (hasLiveMiniPip && PipController.instance.snapshot.playing));
    if (activeTab.isHome && !hasLiveMiniPip && audioPillTab == null) {
      unawaited(NativeBridge.clearActiveWebView());
    }
    final titleText = target.isHome ? '' : (st.title.isNotEmpty ? st.title : target.displayTitle);
    final hostText = target.isHome ? '' : hostOfUrl(target.url);
    final subtitleText = target.isHome ? '' : (st.artist.isNotEmpty ? st.artist : hostText);
    final thumbUrl = target.isHome
        ? ''
        : (st.artworkUrl.isNotEmpty ? st.artworkUrl : resolveMediaThumbUrl(target));
    final hasNext = target.isHome ? false : PipController.hasNextHintForUrl(target.url);
    final inlineWebActive = inlineWebPlayerTabId != null;
    final bgNotifEligible = backgroundPlay &&
        !target.isHome &&
        !target.incognito &&
        (playing || st.hasActiveMedia || hasLiveMiniPip || audioPillTab != null);
    final posBucket = st.currentTimeSec.isFinite && st.currentTimeSec >= 0
        ? (st.currentTimeSec / 3.0).floor()
        : 0;
    final durFloor = st.durationSec.isFinite && st.durationSec > 0
        ? st.durationSec.floor()
        : 0;
    final sig = '$playingVideo|$playing|$eligible|$hasLiveMiniPip|$inlineWebActive|${audioState.active}|$effectiveAutoPip|$bgNotifEligible|$hasNext|$titleText|$subtitleText|$thumbUrl|$durFloor|$posBucket|${st.rate}|${target.id}|${target.url}';
    if (!force && sig == _lastMediaSyncSig) return;
    _lastMediaSyncSig = sig;
    unawaited(NativeBridge.syncMediaPipState(
      playingVideo: playingVideo,
      autoPip: effectiveAutoPip,
      bgNotif: bgNotifEligible,
      title: titleText,
      subtitle: subtitleText,
      playing: playing,
      thumbUrl: thumbUrl,
      hasNext: hasNext,
      eligible: eligible,
      hasLiveMiniPip: hasLiveMiniPip,
      inlineWebPlayerActive: inlineWebActive,
      durationSec: st.durationSec,
      positionSec: st.currentTimeSec,
      rate: st.rate,
      mediaTabId: webControllers[target.id]?.viewId,
      audioOnly: audioState.active,
      pageUrl: target.url,
      isPrivate: target.incognito,
    ));
  }

  bool canAutoMiniPip(BrowserTab? tab) {
    if (tab == null || audioState.active || isBrowseFeedPage(tab.url)) return false;
    if (inPipMode || inPipEntering || inInlineWebPlayer || splitActive) return false;
    if (tab.isHome || tab.incognito || !tab.mediaState.hasVideo || !tab.mediaState.playing) return false;
    return true;
  }

  bool canAutoAudioPill(BrowserTab? tab) {
    if (tab == null || !backgroundPlay || audioState.active) return false;
    if (inPipMode || inPipEntering || inInlineWebPlayer) return false;
    if (tab.isHome || tab.incognito || !tab.mediaState.playing) return false;
    return !tab.mediaState.hasVideo;
  }

  void openWebAudioPill(BrowserTab tab, {bool fromRoute = false}) {
    if (tab.isHome || tab.incognito || audioState.active) return;
    AppLog.crumb('AudioPill', 'open host=${hostOfUrl(tab.url)} fromRoute=$fromRoute');
    final wv = webControllers[tab.id];
    unawaited(wv?.armSeamlessReparent(4500));
    unawaited(wv?.setPipLowPower(true));
    if (inlinePip != null) {
      closeInlineMiniPip(resumePage: inlinePip!.liveWebTabId == tab.id);
    }
    webAudioPillTabId = tab.id;
    _webAudioPillCameFromPip = false;
    _floatingMediaFromRoute = fromRoute;
    unawaited(wv?.setPaused(false));
    _syncAutoplayGuards();
    syncActiveTabPipState(force: true);
    mediaRevision.value++;
    notifyListeners();
  }

  void closeWebAudioPill({bool pauseMedia = false}) {
    final tid = webAudioPillTabId;
    if (tid == null) return;
    AppLog.crumb('AudioPill', 'close pause=$pauseMedia');
    final wv = webControllers[tid];
    if (_webAudioPillCameFromPip) {
      unawaited(wv?.pipCommand('try{if(window.__lqPip)window.__lqPip.exit();}catch(e){}'));
    }
    unawaited(wv?.setPipLowPower(false));
    if (pauseMedia) {
      if (centralMedia.current.isWeb) {
        unawaited(centralMedia.pause());
      } else {
        unawaited(wv?.mediaControl('pause'));
      }
    } else {
      unawaited(wv?.armSeamlessReparent(4500));
    }
    webAudioPillTabId = null;
    _webAudioPillCameFromPip = false;
    _floatingMediaFromRoute = false;
    _syncAutoplayGuards();
    syncActiveTabPipState(force: true);
    mediaRevision.value++;
    notifyListeners();
  }

  final Map<int, ({bool wantPlaying, DateTime until})> _optimisticMediaPlay = {};

  void toggleWebAudioPillPlayPause() {
    final tid = webAudioPillTabId;
    if (tid == null) return;
    final tab = webAudioPillTab;
    if (tab == null) return;
    final wantPlay = !tab.mediaState.playing;
    _optimisticMediaPlay[tid] = (
      wantPlaying: wantPlay,
      until: DateTime.now().add(const Duration(milliseconds: 1400)),
    );
    tab.mediaState = tab.mediaState.copyWith(
      playing: wantPlay,
      userInitiated: wantPlay ? true : tab.mediaState.userInitiated,
    );
    mediaRevision.value++;
    _syncAutoplayGuards();
    // Always control the exact tab displayed in the Audio Mini-Pill directly, AND keep Central Hub synced
    // so a muted preview video on the foreground tab can never steal the Play/Pause command.
    unawaited(webControllers[tid]?.mediaControl(wantPlay ? 'play' : 'pause'));
    if (centralMedia.current.isWeb && centralMedia.current.tabViewId == webControllers[tid]?.viewId) {
      unawaited(wantPlay ? centralMedia.play() : centralMedia.pause());
    } else {
      syncActiveTabPipState(force: true);
    }
  }

  void webAudioPillNext() {
    final tid = webAudioPillTabId;
    if (tid == null) return;
    final wv = webControllers[tid];
    if (wv == null) return;
    _optimisticMediaPlay.remove(tid);
    unawaited(wv.setPaused(false));
    if (centralMedia.current.isWeb && centralMedia.current.tabViewId == wv.viewId) {
      unawaited(centralMedia.next());
    } else {
      unawaited(wv.mediaControl('next'));
    }
  }

  void webAudioPillPrev() {
    final tid = webAudioPillTabId;
    if (tid == null) return;
    final wv = webControllers[tid];
    if (wv == null) return;
    _optimisticMediaPlay.remove(tid);
    unawaited(wv.setPaused(false));
    if (centralMedia.current.isWeb && centralMedia.current.tabViewId == wv.viewId) {
      unawaited(centralMedia.prev());
    } else {
      unawaited(wv.mediaControl('prev'));
    }
  }

  void returnToWebAudioPillTab() {
    final tid = webAudioPillTabId;
    if (tid == null) return;
    final idx = tabs.indexWhere((t) => t.id == tid);
    if (idx >= 0 && idx != currentIndex) {
      selectTab(idx);
    } else {
      final wv = webControllers[tid];
      final tab = webAudioPillTab;
      final wasPlaying = tab?.mediaState.playing == true;
      unawaited(wv?.armSeamlessReparent(4500));
      unawaited(wv?.setPipLowPower(false));
      if (_webAudioPillCameFromPip) {
        unawaited(wv?.pipCommand('try{if(window.__lqPip){window.__lqPip.exit();${wasPlaying ? 'window.__lqPip.resume&&window.__lqPip.resume();' : ''}}}catch(e){}'));
      }
      webAudioPillTabId = null;
      _webAudioPillCameFromPip = false;
      _floatingMediaFromRoute = false;
      _syncAutoplayGuards();
      syncActiveTabPipState(force: true);
      mediaRevision.value++;
      notifyListeners();
    }
  }

  void onAppRouteChanged({required int depth, required bool hideOverlay}) {
    final prevDepth = subRouteDepth;
    final prevHide = hideFloatingMediaOverlay;
    if (prevHide != hideOverlay) {
      final hostedTid = inlinePip?.liveWebTabId ?? webAudioPillTabId;
      if (hostedTid != null) {
        unawaited(webControllers[hostedTid]?.armSeamlessReparent(4500));
      }
    }
    subRouteDepth = depth;
    hideFloatingMediaOverlay = hideOverlay;
    if (depth > 0 && prevDepth == 0 && !hideOverlay && inlinePip == null && webAudioPillTabId == null) {
      final t = activeTab;
      if (canAutoMiniPip(t)) {
        openLiveWebMiniPip(t, switchTab: false, fromRoute: true);
        return;
      } else if (canAutoAudioPill(t)) {
        openWebAudioPill(t, fromRoute: true);
        return;
      }
    } else if (depth == 0 && prevDepth > 0 && _floatingMediaFromRoute) {
      final t = activeTab;
      if (inlinePip?.liveWebTabId == t.id) {
        final wasPlaying = t.mediaState.playing || PipController.instance.snapshot.playing;
        PipController.instance.markTrustWindow();
        if (wasPlaying) PipController.instance.prefillStablePlayback(t.id);
        unawaited(webControllers[t.id]?.armSeamlessReparent(4500));
        unawaited(webControllers[t.id]?.pipCommand('try{if(window.__lqPip){window.__lqPip.exit();${wasPlaying ? 'window.__lqPip.resume&&window.__lqPip.resume();' : ''}}}catch(e){}'));
        inlinePip = null;
        _floatingMediaFromRoute = false;
        PipController.instance.close();
        _syncAutoplayGuards();
        syncActiveTabPipState(force: true);
        notifyListeners();
        return;
      } else if (webAudioPillTabId == t.id) {
        final wasPlaying = t.mediaState.playing;
        unawaited(webControllers[t.id]?.armSeamlessReparent(4500));
        unawaited(webControllers[t.id]?.setPipLowPower(false));
        if (_webAudioPillCameFromPip) {
          unawaited(webControllers[t.id]?.pipCommand('try{if(window.__lqPip){window.__lqPip.exit();${wasPlaying ? 'window.__lqPip.resume&&window.__lqPip.resume();' : ''}}}catch(e){}'));
        }
        webAudioPillTabId = null;
        _webAudioPillCameFromPip = false;
        _floatingMediaFromRoute = false;
        _syncAutoplayGuards();
        syncActiveTabPipState(force: true);
        mediaRevision.value++;
        notifyListeners();
        return;
      }
    }
    if (prevDepth != depth || prevHide != hideOverlay) {
      notifyListeners();
    }
  }

  void _autoMiniPipOnLeave(BrowserTab? fromTab, BrowserTab? toTab) {
    if (fromTab == null || fromTab.id == toTab?.id) return;
    if (inlinePip?.liveWebTabId == fromTab.id || webAudioPillTabId == fromTab.id) return;
    if (canAutoMiniPip(fromTab)) {
      openLiveWebMiniPip(fromTab, switchTab: false, fromRoute: false);
    } else if (canAutoAudioPill(fromTab)) {
      openWebAudioPill(fromTab, fromRoute: false);
    } else if (backgroundPlay && (fromTab.mediaState.playing || fromTab.mediaState.hasActiveMedia)) {
      unawaited(webControllers[fromTab.id]?.armSeamlessReparent(4500));
    } else if (!backgroundPlay && fromTab.mediaState.playing) {
      unawaited(webControllers[fromTab.id]?.mediaControl('pause'));
    }
  }

  BrowserTab openNewTab({
    String url = '',
    bool incognito = false,
    bool select = true,
    int openerId = -1,
    String openerHost = '',
  }) {
    final prevTab = (select && tabs.isNotEmpty) ? activeTab : null;
    final t = BrowserTab(
      id: _nextTabId++,
      incognito: incognito,
      url: url,
      openerId: openerId,
      openerHost: openerHost,
    );
    if (url.isNotEmpty) {
      t.title = hostOfUrl(url);
      prefetchSponsorBlockIfYoutube(t);
    }
    tabs.add(t);
    if (select) {
      // Use the ahead-of-time cached snapshot when present so switching never triggers
      // a synchronous main-thread webView.draw() during the switch frame.
      if (prevTab != null && !prevTab.isHome && !prevTab.isSleeping && !_tabSnapshots.containsKey(prevTab.id)) {
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (tabs.any((x) => x.id == prevTab.id && !x.isSleeping && !x.isHome)) {
            unawaited(captureTabSnapshot(prevTab, allowSurfaceCopy: false));
          }
        });
      }
      _autoMiniPipOnLeave(prevTab, t);
      currentIndex = tabs.length - 1;
      barVisible = true;
      ptrProgress = 0.0;
      ptrArmed = false;
      ptrStateNotifier.value = (progress: 0.0, armed: false, triggered: false);
      loadProgressNotifier.value = t.isHome ? 1.0 : t.progress;
      syncActiveTabPipState(force: true);
    }
    _hibernateIdleTabsIfNeeded();
    syncWindowSecurity();
    _bumpTabs();
    notifyListeners();
    if (!incognito) unawaited(_persistSession());
    return t;
  }

  void selectTab(int index) {
    if (index < 0 || index >= tabs.length) return;
    final prevTab = tabs.isNotEmpty ? activeTab : null;
    final t = tabs[index];
    if (prevTab?.id != t.id) {
      AppLog.crumb('Tab', 'switch -> ${t.isHome ? "home" : (t.incognito ? "<private>" : hostOfUrl(t.url))} (${index + 1}/${tabs.length})');
    }
    if (prevTab != null && prevTab.id != t.id) {
      if (!prevTab.isHome && !prevTab.isSleeping && !_tabSnapshots.containsKey(prevTab.id)) {
        WidgetsBinding.instance.addPostFrameCallback((_) {
          if (tabs.any((x) => x.id == prevTab.id && !x.isSleeping && !x.isHome)) {
            unawaited(captureTabSnapshot(prevTab, allowSurfaceCopy: false));
          }
        });
      }
      _autoMiniPipOnLeave(prevTab, t);
    }
    currentIndex = index;
    t.lastUsedMs = DateTime.now().millisecondsSinceEpoch;
    t.isSleeping = false;
    if (inlinePip?.liveWebTabId == t.id) {
      final wasPlaying = t.mediaState.playing || PipController.instance.snapshot.playing;
      PipController.instance.markTrustWindow();
      if (wasPlaying) PipController.instance.prefillStablePlayback(t.id);
      unawaited(webControllers[t.id]?.armSeamlessReparent(4500));
      unawaited(webControllers[t.id]?.pipCommand('try{if(window.__lqPip){window.__lqPip.exit();${wasPlaying ? 'window.__lqPip.resume&&window.__lqPip.resume();' : ''}}}catch(e){}'));
      inlinePip = null;
      _floatingMediaFromRoute = false;
      PipController.instance.close();
    }
    if (webAudioPillTabId == t.id) {
      final wasPlaying = t.mediaState.playing;
      unawaited(webControllers[t.id]?.armSeamlessReparent(4500));
      unawaited(webControllers[t.id]?.setPipLowPower(false));
      if (_webAudioPillCameFromPip) {
        unawaited(webControllers[t.id]?.pipCommand('try{if(window.__lqPip){window.__lqPip.exit();${wasPlaying ? 'window.__lqPip.resume&&window.__lqPip.resume();' : ''}}}catch(e){}'));
      }
      webAudioPillTabId = null;
      _webAudioPillCameFromPip = false;
      _floatingMediaFromRoute = false;
    }
    if (inlineWebPlayerTabId != null && inlineWebPlayerTabId != t.id) {
      inlineWebPlayerTabId = null;
    }
    if (distractionSession != null && distractionSession!.tabId != t.id) {
      finishDistractionMode(silent: true);
    }
    if (!t.isHome) {
      unawaited(webControllers[t.id]?.setActive());
      unawaited(webControllers[t.id]?.setPaused(false));
    }
    if (splitTabId == t.id) {
      splitTabId = -1;
      splitFocusSecondary = false;
    }
    barVisible = true;
    ptrProgress = 0.0;
    ptrArmed = false;
    ptrStateNotifier.value = (progress: 0.0, armed: false, triggered: false);
    loadProgressNotifier.value = t.isHome ? 1.0 : t.progress;
    _hibernateIdleTabsIfNeeded();
    syncWindowSecurity();
    syncActiveTabPipState(force: true);
    _bumpTabs();
    notifyListeners();
    unawaited(_persistSession());
  }

  /// Switches to the adjacent tab within the same mode (Normal / Private) for address-pill swipe gestures.
  bool switchAdjacentModeTab(int delta) {
    if (tabs.length <= 1) return false;
    final cur = activeTab;
    final sameMode = <int>[];
    for (var i = 0; i < tabs.length; i++) {
      if (tabs[i].incognito == cur.incognito) sameMode.add(i);
    }
    if (sameMode.length <= 1) return false;
    final pos = sameMode.indexOf(currentIndex);
    if (pos < 0) return false;
    final step = delta >= 0 ? 1 : -1;
    final nextIdx = sameMode[(pos + step + sameMode.length) % sameMode.length];
    if (nextIdx == currentIndex) return false;
    selectTab(nextIdx);
    return true;
  }

  void openBackgroundTab(
    String url, {
    bool incognito = false,
    int openerId = -1,
    String openerHost = '',
  }) {
    final u = url.trim();
    if (u.isEmpty) return;
    openNewTab(
      url: u,
      incognito: incognito,
      select: false,
      openerId: openerId,
      openerHost: openerHost,
    );
    notify('Opened in background tab');
  }

  void setToolbarVisibility(bool visible) {
    final next = (!overlayToolbar || !autoHideToolbar) ? true : visible;
    if (distractionSession != null && distractionSession!.hudVisible != next) {
      distractionSession!.hudVisible = next;
      notifyListeners();
    }
    if (barVisibleNotifier.value == next) return;
    barVisibleNotifier.value = next;
  }

  void updatePullRefresh(double progress, bool armed, bool triggered) {
    ptrProgress = progress;
    ptrArmed = armed;
    ptrStateNotifier.value = (progress: progress, armed: armed, triggered: triggered);
  }

  List<String> _normalizeToolbarItems(Iterable<String> raw) {
    final validIds = kAllToolbarActions.map((a) => a.id).toSet();
    final seen = <String>{};
    final out = <String>[];
    for (final id in raw) {
      if (validIds.contains(id) && seen.add(id)) {
        out.add(id);
        if (out.length >= kToolbarMaxItems) break;
      }
    }
    if (!seen.contains('menu')) {
      if (out.length >= kToolbarMaxItems) out.removeLast();
      out.add('menu');
    }
    return out;
  }

  void addToolbarControl(String id) {
    if (!kAllToolbarActions.any((a) => a.id == id)) return;
    if (toolbarItems.contains(id)) return;
    if (toolbarItems.length >= kToolbarMaxItems) {
      notify('Toolbar can hold only $kToolbarMaxItems icons. Drag one down to remove.');
      return;
    }
    toolbarItems.add(id);
    toolbarRevision.value++;
    unawaited(saveSettings());
    notifyListeners();
  }

  void removeToolbarControl(String id) {
    if (id == 'menu') {
      notify('3-dot Menu stays on toolbar · drag to move it');
      return;
    }
    final idx = toolbarItems.indexOf(id);
    if (idx < 0) return;
    toolbarItems.removeAt(idx);
    if (idx < toolbarLeft) {
      toolbarLeft = (toolbarLeft - 1).clamp(0, toolbarItems.length);
    } else if (toolbarLeft > toolbarItems.length) {
      toolbarLeft = toolbarItems.length;
    }
    toolbarRevision.value++;
    unawaited(saveSettings());
    notifyListeners();
  }

  void setToolbarLeft(int count) {
    toolbarLeft = count.clamp(0, toolbarItems.length);
    toolbarRevision.value++;
    unawaited(saveSettings());
    notifyListeners();
  }

  BrowserTab duplicateTab(BrowserTab src) {
    final dup = openNewTab(url: src.url, incognito: src.incognito, select: true);
    dup.groupId = src.groupId;
    notify('Tab duplicated');
    return dup;
  }

  void reorderToolbarControl(int oldIndex, int newIndex) {
    if (oldIndex < 0 || oldIndex >= toolbarItems.length) return;
    var target = newIndex;
    if (target > oldIndex) target -= 1;
    target = target.clamp(0, toolbarItems.length - 1);
    final item = toolbarItems.removeAt(oldIndex);
    toolbarItems.insert(target, item);
    toolbarRevision.value++;
    unawaited(saveSettings());
    notifyListeners();
  }

  /// Directly places an existing or new icon at [targetIndex] on the live toolbar.
  /// When [isGap] is false, [targetIndex] is the exact visual slot the user dropped onto
  /// (so dragging an item right by 1 slot actually moves it there instead of no-oping).
  void placeToolbarControlAt(String id, int targetIndex, {int? nextLeftCount, bool isGap = false}) {
    if (!kAllToolbarActions.any((a) => a.id == id)) return;
    final existingIdx = toolbarItems.indexOf(id);
    if (existingIdx >= 0) {
      toolbarItems.removeAt(existingIdx);
      var ins = targetIndex;
      if (isGap && existingIdx < ins) ins -= 1;
      ins = ins.clamp(0, toolbarItems.length);
      toolbarItems.insert(ins, id);
    } else {
      if (toolbarItems.length >= kToolbarMaxItems) {
        notify('Toolbar holds up to $kToolbarMaxItems icons · drag one down to remove');
        return;
      }
      final ins = targetIndex.clamp(0, toolbarItems.length);
      toolbarItems.insert(ins, id);
    }
    if (nextLeftCount != null) {
      toolbarLeft = nextLeftCount.clamp(0, toolbarItems.length);
    } else if (toolbarLeft > toolbarItems.length) {
      toolbarLeft = toolbarItems.length;
    }
    toolbarRevision.value++;
    unawaited(saveSettings());
    notifyListeners();
  }

  /// Moves a toolbar icon one step left (-1) or right (+1), smoothly crossing the
  /// address pill boundary in single-row mode.
  bool moveToolbarControlStep(String id, int delta) {
    final idx = toolbarItems.indexOf(id);
    if (idx < 0 || delta == 0) return false;
    final leftCount = toolbarLeft.clamp(0, toolbarItems.length);
    if (toolbarRows == 1) {
      if (delta > 0 && idx == leftCount - 1) {
        // Cross from right edge of left group to left edge of right group (across URL pill)
        toolbarLeft = (leftCount - 1).clamp(0, toolbarItems.length);
        toolbarRevision.value++;
        unawaited(saveSettings());
        notifyListeners();
        return true;
      }
      if (delta < 0 && idx == leftCount) {
        // Cross from left edge of right group to right edge of left group (across URL pill)
        toolbarLeft = (leftCount + 1).clamp(0, toolbarItems.length);
        toolbarRevision.value++;
        unawaited(saveSettings());
        notifyListeners();
        return true;
      }
    }
    final nextIdx = idx + (delta > 0 ? 1 : -1);
    if (nextIdx < 0 || nextIdx >= toolbarItems.length) return false;
    final item = toolbarItems.removeAt(idx);
    toolbarItems.insert(nextIdx, item);
    toolbarRevision.value++;
    unawaited(saveSettings());
    notifyListeners();
    return true;
  }

  void resetToolbarDefaults() {
    toolbarItems = List<String>.from(kDefaultToolbarItems);
    toolbarLeft = 0;
    toolbarRows = 1;
    toolbarRevision.value++;
    unawaited(saveSettings());
    notify('Toolbar reset to default');
    notifyListeners();
  }

  static const Set<String> _searchHosts = {
    'google.com', 'google.co.in', 'duckduckgo.com', 'bing.com',
    'search.brave.com', 'startpage.com', 'ecosia.org', 'search.yahoo.com',
  };

  List<FrequentSite> frequentlyVisited({int limit = 8}) {
    final counts = <String, int>{};
    final latest = <String, HistoryEntry>{};
    for (final h in history) {
      final host = hostOfUrl(h.url);
      if (host.isEmpty || _searchHosts.contains(host)) continue;
      counts[host] = (counts[host] ?? 0) + 1;
      latest.putIfAbsent(host, () => h);
    }
    final list = counts.entries.map((e) {
      final h = latest[e.key]!;
      return FrequentSite(host: e.key, title: h.title, url: h.url, visits: e.value);
    }).toList()
      ..sort((a, b) => b.visits.compareTo(a.visits));
    return list.take(limit).toList(growable: false);
  }

  bool hasLiveOpener(BrowserTab tab) =>
      tab.openerId >= 0 && tab.openerId != tab.id && tabs.any((t) => t.id == tab.openerId);

  void closeTab(int index, {bool recordHistory = true, bool silent = false}) {
    if (index < 0 || index >= tabs.length) return;
    final t = tabs[index];
    AppLog.crumb('Tab', 'close ${t.isHome ? "home" : (t.incognito ? "<private>" : hostOfUrl(t.url))} (rem=${tabs.length - 1})');
    if (distractionSession?.tabId == t.id) {
      finishDistractionMode(silent: true);
    }
    _lastSiteProfileSig.remove(t.id);
    _sbHealLastMs.remove(t.id);
    final wasCurrent = index == currentIndex;
    final opener = t.openerId;
    ClosedTab? closedEntry;
    if (recordHistory && !t.incognito && t.url.startsWith('http')) {
      closedEntry = ClosedTab(
        url: t.url,
        title: t.displayTitle,
        closedAtMs: DateTime.now().millisecondsSinceEpoch,
        groupId: t.groupId,
      );
      recentlyClosed.insert(0, closedEntry);
      if (recentlyClosed.length > 25) recentlyClosed.removeLast();
    }
    if (t.id == splitTabId) {
      splitTabId = -1;
      splitFocusSecondary = false;
    }
    if (inlinePip?.liveWebTabId == t.id) {
      closeInlineMiniPip(resumePage: false);
    }
    if (webAudioPillTabId == t.id) {
      webAudioPillTabId = null;
      _webAudioPillCameFromPip = false;
      _floatingMediaFromRoute = false;
    }
    if (webAudioPlayerTabId == t.id) webAudioPlayerTabId = null;
    if (inlineWebPlayerTabId == t.id) inlineWebPlayerTabId = null;
    _autoplayGuardState.remove(t.id);
    _optimisticMediaPlay.remove(t.id);
    PlayerSyncEngine.instance.clearIfTabClosed(t.id);
    clearTabSnapshot(t.id);
    webControllers.remove(t.id)?.dispose();
    _syncAutoplayGuards();
    tabs.removeAt(index);
    if (tabs.isEmpty) {
      tabs.add(BrowserTab(id: _nextTabId++));
      currentIndex = 0;
    } else if (wasCurrent && opener >= 0) {
      final openerIdx = tabs.indexWhere((tab) => tab.id == opener);
      if (openerIdx >= 0) {
        currentIndex = openerIdx;
      } else if (currentIndex >= tabs.length) {
        currentIndex = tabs.length - 1;
      }
    } else if (currentIndex >= tabs.length) {
      currentIndex = tabs.length - 1;
    } else if (index < currentIndex) {
      currentIndex = (currentIndex - 1).clamp(0, tabs.length - 1);
    }
    if (wasCurrent && tabs.isNotEmpty) {
      final nextTab = tabs[currentIndex];
      nextTab.lastUsedMs = DateTime.now().millisecondsSinceEpoch;
      nextTab.isSleeping = false;
      if (!nextTab.isHome) {
        unawaited(webControllers[nextTab.id]?.setActive());
        unawaited(webControllers[nextTab.id]?.setPaused(false));
      }
      barVisible = true;
      ptrProgress = 0.0;
      ptrArmed = false;
      ptrStateNotifier.value = (progress: 0.0, armed: false, triggered: false);
      loadProgressNotifier.value = nextTab.isHome ? 1.0 : nextTab.progress;
      _hibernateIdleTabsIfNeeded();
    }
    if (t.incognito && !tabs.any((tab) => tab.incognito)) {
      _cleanupAfterLastPrivateTabClosed();
    }
    syncWindowSecurity();
    syncActiveTabPipState(force: true);
    if (!silent && closedEntry != null) {
      final snap = closedEntry;
      notify('Tab closed', actionLabel: 'Undo', onAction: () => restoreClosedTab(snap));
    }
    _bumpTabs();
    notifyListeners();
    unawaited(_persistSession());
  }

  void closeAllTabs({bool incognitoOnly = false}) {
    final toKeep = <BrowserTab>[];
    for (final t in tabs) {
      final keep = t.pinned || (incognitoOnly && !t.incognito);
      if (keep) {
        toKeep.add(t);
      } else {
        if (distractionSession?.tabId == t.id) {
          finishDistractionMode(silent: true);
        }
        if (splitTabId == t.id) {
          splitTabId = -1;
          splitFocusSecondary = false;
        }
        if (inlinePip?.liveWebTabId == t.id) {
          closeInlineMiniPip(resumePage: false);
        }
        if (webAudioPillTabId == t.id) {
          webAudioPillTabId = null;
          _webAudioPillCameFromPip = false;
          _floatingMediaFromRoute = false;
        }
        if (webAudioPlayerTabId == t.id) webAudioPlayerTabId = null;
        if (inlineWebPlayerTabId == t.id) inlineWebPlayerTabId = null;
        _autoplayGuardState.remove(t.id);
        _optimisticMediaPlay.remove(t.id);
        _sbHealLastMs.remove(t.id);
        PlayerSyncEngine.instance.clearIfTabClosed(t.id);
        clearTabSnapshot(t.id);
        webControllers.remove(t.id)?.dispose();
        _lastSiteProfileSig.remove(t.id);
      }
    }
    _syncAutoplayGuards();
    tabs
      ..clear()
      ..addAll(toKeep);
    if (tabs.isEmpty) tabs.add(BrowserTab(id: _nextTabId++));
    currentIndex = 0;
    final nextTab = tabs[0];
    nextTab.lastUsedMs = DateTime.now().millisecondsSinceEpoch;
    nextTab.isSleeping = false;
    if (!nextTab.isHome) {
      unawaited(webControllers[nextTab.id]?.setActive());
      unawaited(webControllers[nextTab.id]?.setPaused(false));
    }
    barVisible = true;
    ptrProgress = 0.0;
    ptrArmed = false;
    ptrStateNotifier.value = (progress: 0.0, armed: false, triggered: false);
    loadProgressNotifier.value = nextTab.isHome ? 1.0 : nextTab.progress;
    if (!tabs.any((tab) => tab.incognito)) {
      _cleanupAfterLastPrivateTabClosed();
    }
    syncWindowSecurity();
    syncActiveTabPipState(force: true);
    _bumpTabs();
    notifyListeners();
    unawaited(_persistSession());
  }

  TabGroup createTabGroup(String name, int colorValue, {String icon = 'folder'}) {
    final g = TabGroup(id: _nextGroupId++, name: name.trim(), colorValue: colorValue, icon: icon);
    tabGroups.add(g);
    _bumpTabs();
    notifyListeners();
    unawaited(_persistSession());
    return g;
  }

  Future<void> saveTabs() => _persistSession();

  void clearRecentlyClosed() {
    if (recentlyClosed.isEmpty) return;
    recentlyClosed.clear();
    _bumpTabs();
    notifyListeners();
    unawaited(_persistSession());
  }

  void goHome(BrowserTab tab) {
    if (canAutoMiniPip(tab)) {
      openLiveWebMiniPip(tab, switchTab: false, fromRoute: false);
      openNewTab(incognito: tab.incognito, select: true);
      return;
    } else if (canAutoAudioPill(tab)) {
      openWebAudioPill(tab, fromRoute: false);
      openNewTab(incognito: tab.incognito, select: true);
      return;
    }
    if (distractionSession?.tabId == tab.id) {
      finishDistractionMode(silent: true);
    }
    PipController.instance.clearTabPlayback(tab.id);
    tab.isSleeping = false;
    tab.pageErrorMessage = null;
    tab.pageErrorCode = 0;
    clearTabSnapshot(tab.id);
    tab.url = '';
    tab.title = '';
    tab.adultBlockedUrl = null;
    tab.adultBlockedHost = null;
    tab.progress = 1.0;
    tab.canGoBack = false;
    tab.canGoForward = false;
    tab.openerId = -1;
    tab.openerHost = '';
    tab.detectedStreams.clear();
    tab.ytCapturedStreams.clear();
    tab.mediaState = PageMediaState.empty;
    tab.pipVideoState = 0;
    webControllers.remove(tab.id)?.dispose();
    _lastSiteProfileSig.remove(tab.id);
    if (tab.id == focusedTab.id) {
      loadProgressNotifier.value = 1.0;
    }
    syncActiveTabPipState(force: true);
    _bumpTabs();
    notifyListeners();
    unawaited(_persistSession());
  }

  static String _canonicalHistoryKey(String rawUrl) {
    final trimmed = rawUrl.trim();
    final ytId = SponsorBlockEngine.extractYoutubeVideoId(trimmed);
    if (ytId != null && ytId.isNotEmpty) return 'yt:$ytId';
    final uri = Uri.tryParse(trimmed);
    if (uri == null || uri.host.isEmpty) return trimmed;
    var host = uri.host.toLowerCase();
    if (host.startsWith('www.')) {
      host = host.substring(4);
    } else if (host.startsWith('m.')) {
      host = host.substring(2);
    }
    var path = uri.path;
    if (path.length > 1 && path.endsWith('/')) {
      path = path.substring(0, path.length - 1);
    } else if (path == '/') {
      path = '';
    }
    if (uri.queryParameters.isEmpty) return '$host$path';
    const volatileParams = {
      't',
      'si',
      'pp',
      'feature',
      'app',
      'fbclid',
      'gclid',
      'ref',
      'ref_src',
      'ref_url',
      'source',
    };
    final keptKeys = uri.queryParameters.keys
        .where((k) {
          final lk = k.toLowerCase();
          return !volatileParams.contains(lk) && !lk.startsWith('utm_');
        })
        .toList()
      ..sort();
    if (keptKeys.isEmpty) return '$host$path';
    final qs = keptKeys.map((k) => '$k=${uri.queryParameters[k]}').join('&');
    return '$host$path?$qs';
  }

  static bool _isErrorPageTitle(String rawTitle) {
    final t = rawTitle.trim().toLowerCase();
    if (t.isEmpty) return false;
    return t == 'webpage not available' ||
        t == 'web page not available' ||
        t == 'about:blank' ||
        t.startsWith('chrome-error://');
  }

  static String formatCompactCount(int n) {
    if (n >= 1000000) return '${(n / 1000000).toStringAsFixed(1)}M';
    if (n >= 1000) return '${(n / 1000).toStringAsFixed(n >= 100000 ? 0 : 1)}K';
    return '$n';
  }

  void recordHistory(String url, String title) {
    if (!url.startsWith('http')) return;
    if (_isErrorPageTitle(title)) return;
    final key = _canonicalHistoryKey(url);
    final cleanTitle = title.trim();
    history.removeWhere((h) => _canonicalHistoryKey(h.url) == key);
    history.insert(0, HistoryEntry(url: url, title: cleanTitle.isEmpty ? hostOfUrl(url) : cleanTitle, timeMs: DateTime.now().millisecondsSinceEpoch));
    if (history.length > 300) history.removeLast();
    unawaited(_persistHistory());
  }

  void updateHistoryTitle(String url, String title) {
    if (!url.startsWith('http')) return;
    final cleanTitle = title.trim();
    if (cleanTitle.isEmpty || _isErrorPageTitle(cleanTitle)) return;
    final key = _canonicalHistoryKey(url);
    final idx = history.indexWhere((h) => _canonicalHistoryKey(h.url) == key);
    if (idx < 0) return;
    final existing = history[idx];
    if (existing.title == cleanTitle) return;
    history[idx] = HistoryEntry(url: existing.url, title: cleanTitle, timeMs: existing.timeMs);
    unawaited(_persistHistory());
  }

  void removeRecentSearch(String query) {
    final low = query.trim().toLowerCase();
    final before = recentSearches.length;
    recentSearches.removeWhere((r) => r.toLowerCase() == low);
    if (recentSearches.length != before) {
      unawaited(saveSettings());
      notifyListeners();
    }
  }

  void clearRecentSearches() {
    if (recentSearches.isEmpty) return;
    recentSearches.clear();
    unawaited(saveSettings());
    notifyListeners();
  }

  void clearHistory() {
    history.clear();
    recentSearches.clear();
    for (final c in webControllers.values) {
      c.clearHistory();
    }
    unawaited(_persistHistory(immediate: true));
    unawaited(saveSettings());
    notify('History & recent searches cleared');
  }

  bool isBookmarked(String url, {bool incognito = false}) =>
      (incognito ? privateBookmarks : bookmarks).any((b) => b.url == url);

  void toggleBookmark(BrowserTab tab, {String folder = ''}) {
    if (tab.isHome) return;
    final list = tab.incognito ? privateBookmarks : bookmarks;
    final idx = list.indexWhere((b) => b.url == tab.url);
    if (idx >= 0) {
      list.removeAt(idx);
      notify(tab.incognito ? 'Private bookmark removed' : 'Bookmark removed');
    } else {
      list.insert(
        0,
        Bookmark(
          url: tab.url,
          title: tab.displayTitle,
          folder: tab.incognito ? '' : folder,
          addedAtMs: DateTime.now().millisecondsSinceEpoch,
        ),
      );
      notify(tab.incognito ? 'Saved to Private bookmarks' : 'Bookmarked');
    }
    unawaited(_persistBookmarks());
    notifyListeners();
  }

  void removeBookmark(String url) {
    bookmarks.removeWhere((b) => b.url == url);
    unawaited(_persistBookmarks());
    notifyListeners();
  }

  void addBookmarkFolder(String name) {
    final clean = name.trim();
    if (clean.isEmpty || bookmarkFolders.contains(clean)) return;
    bookmarkFolders.add(clean);
    unawaited(_persistBookmarks());
    notifyListeners();
  }

  String uaPresetFor(BrowserTab tab) {
    if (tab.incognito) return tab.privateUaPreset ?? 'auto';
    final h = hostOfUrl(tab.url);
    if (h.isNotEmpty && siteUaPresetMap.containsKey(h)) return siteUaPresetMap[h]!;
    return 'auto';
  }

  String customUaFor(BrowserTab tab) {
    if (tab.incognito) return tab.privateCustomUa ?? '';
    final h = hostOfUrl(tab.url);
    if (h.isNotEmpty && siteCustomUaMap.containsKey(h)) return siteCustomUaMap[h]!;
    return '';
  }

  void setUserAgentForTab(BrowserTab tab, String preset, {String customUa = ''}) {
    final cleanPreset = preset.trim().isEmpty ? 'auto' : preset.trim();
    final cleanCustom = customUa.trim();
    final h = hostOfUrl(tab.url);
    if (tab.incognito) {
      tab.privateUaPreset = cleanPreset == 'auto' ? null : cleanPreset;
      tab.privateCustomUa = cleanPreset == 'custom' ? cleanCustom : null;
      if (cleanPreset == 'chrome_desktop') {
        tab.privateDesktopOverride = true;
      } else if (cleanPreset == 'chrome_mobile' || cleanPreset == 'safari_ios' || cleanPreset == 'firefox') {
        tab.privateDesktopOverride = false;
      }
    } else if (h.isNotEmpty) {
      if (cleanPreset == 'auto') {
        siteUaPresetMap.remove(h);
        siteCustomUaMap.remove(h);
      } else {
        siteUaPresetMap[h] = cleanPreset;
        if (cleanPreset == 'custom') {
          siteCustomUaMap[h] = cleanCustom;
        } else {
          siteCustomUaMap.remove(h);
        }
      }
      if (cleanPreset == 'chrome_desktop') {
        siteDesktopOn.add(h);
        siteDesktopOff.remove(h);
        unawaited(SiteDesktopPrefs.set(tab.url, true));
      } else if (cleanPreset == 'chrome_mobile' || cleanPreset == 'safari_ios' || cleanPreset == 'firefox') {
        siteDesktopOn.remove(h);
        siteDesktopOff.add(h);
        unawaited(SiteDesktopPrefs.set(tab.url, false));
      }
      unawaited(saveSettings());
    }
    _lastSiteProfileSig.remove(tab.id);
    final wv = webControllers[tab.id];
    if (wv != null) {
      wv.setDynamicBootScript(buildDynamicBootScriptFor(tab));
      if (cleanPreset != 'chrome_desktop') {
        unawaited(wv.evaluateJs(WebViewScripts.mobileResetJs));
      }
      unawaited(wv.setUserAgentPreset(cleanPreset, customUa: cleanCustom));
    }
    notify('User-Agent: ${uaPresetLabel(cleanPreset)}');
    notifyListeners();
  }

  void toggleDesktopForTab(BrowserTab tab) {
    final next = !isDesktopFor(tab);
    if (tab.incognito) {
      tab.privateDesktopOverride = next;
      if (tab.privateUaPreset == 'chrome_mobile' || tab.privateUaPreset == 'chrome_desktop') {
        tab.privateUaPreset = null;
      }
    } else {
      final h = hostOfUrl(tab.url);
      if (h.isNotEmpty) {
        if (next) {
          siteDesktopOn.add(h);
          siteDesktopOff.remove(h);
        } else {
          siteDesktopOn.remove(h);
          siteDesktopOff.add(h);
        }
        final curUa = siteUaPresetMap[h];
        if (curUa == 'chrome_mobile' || curUa == 'chrome_desktop') {
          siteUaPresetMap.remove(h);
        }
        unawaited(SiteDesktopPrefs.set(tab.url, next));
        unawaited(saveSettings());
      }
    }
    _lastSiteProfileSig.remove(tab.id);
    final wv = webControllers[tab.id];
    if (wv != null) {
      wv.setDynamicBootScript(buildDynamicBootScriptFor(tab));
      if (!next) unawaited(wv.evaluateJs(WebViewScripts.mobileResetJs));
      wv.setDesktopMode(next);
    }
    notify(next ? 'Desktop site (Windows Chrome) on' : 'Mobile site on');
    notifyListeners();
  }

  void toggleDarkForTab(BrowserTab tab) {
    final next = !isDarkWebFor(tab);
    final nextMode = next
        ? (darkWebConfig.mode == DarkWebMode.off ? DarkWebMode.smart : darkWebConfig.mode)
        : DarkWebMode.off;
    setDarkModeForTab(tab, nextMode, announce: true);
  }

  void setDarkModeForTab(BrowserTab tab, DarkWebMode mode, {bool announce = false}) {
    final h = hostOfUrl(tab.url);
    final key = DarkEngine.hostKey(h);
    final isOn = mode != DarkWebMode.off;
    final wasOn = isDarkWebFor(tab);
    if (tab.incognito) {
      tab.privateDarkOverride = isOn;
      tab.privateDarkRule = (tab.privateDarkRule ?? const DarkSiteRule()).copyWith(mode: mode);
    } else if (key.isNotEmpty) {
      if (isOn) {
        siteDarkOn.add(h);
        siteDarkOff.remove(h);
      } else {
        siteDarkOn.remove(h);
        siteDarkOff.add(h);
      }
      final updated = Map<String, DarkSiteRule>.from(darkWebConfig.siteRules);
      updated[key] = (updated[key] ?? const DarkSiteRule()).copyWith(mode: mode);
      darkWebConfig = darkWebConfig.copyWith(siteRules: updated);
      unawaited(saveSettings());
    }
    final cfg = darkConfigJsonForTab(tab);
    final bg = darkBgArgbForTab(tab);
    webControllers[tab.id]?.setDarkWeb(isOn, configJson: cfg, bgArgb: bg);
    if (wasOn == isOn || !DarkEngine.needsReloadOnFlip(h)) unawaited(applyDarkEngineToTab(tab));
    if (announce) {
      notify(isOn ? 'Dark mode: ${mode.label}' : 'Dark mode off for site');
    }
    notifyListeners();
  }

  void setDarkRuleForTab(BrowserTab tab, DarkSiteRule? rule) {
    final h = hostOfUrl(tab.url);
    final key = DarkEngine.hostKey(h);
    if (tab.incognito) {
      tab.privateDarkRule = (rule == null || rule.isEmpty) ? null : rule;
      if (rule == null || rule.isEmpty) {
        tab.privateDarkOverride = null;
      } else if (rule.mode != null) {
        tab.privateDarkOverride = rule.mode != DarkWebMode.off;
      }
    } else if (key.isNotEmpty) {
      final updated = Map<String, DarkSiteRule>.from(darkWebConfig.siteRules);
      if (rule == null || rule.isEmpty) {
        updated.remove(key);
        siteDarkOn.remove(h);
        siteDarkOff.remove(h);
      } else {
        updated[key] = rule;
        if (rule.mode == DarkWebMode.off) {
          siteDarkOn.remove(h);
          siteDarkOff.add(h);
        } else if (rule.mode != null) {
          siteDarkOn.add(h);
          siteDarkOff.remove(h);
        }
      }
      darkWebConfig = darkWebConfig.copyWith(siteRules: updated);
      _scheduleDarkConfigSave();
    }
    final on = isDarkWebFor(tab);
    webControllers[tab.id]?.setDarkWeb(
      on,
      configJson: darkConfigJsonForTab(tab),
      bgArgb: darkBgArgbForTab(tab),
    );
    unawaited(applyDarkEngineToTab(tab));
    notifyListeners();
  }

  void removeDarkSiteRule(String hostKey) {
    final clean = DarkEngine.hostKey(hostKey);
    if (clean.isEmpty) return;
    final updated = Map<String, DarkSiteRule>.from(darkWebConfig.siteRules)..remove(clean);
    darkWebConfig = darkWebConfig.copyWith(siteRules: updated);
    siteDarkOn.removeWhere((h) => DarkEngine.hostKey(h) == clean);
    siteDarkOff.removeWhere((h) => DarkEngine.hostKey(h) == clean);
    unawaited(saveSettings());
    refreshDarkEngine();
  }

  void _scheduleDarkConfigSave() {
    _darkSaveDebounce?.cancel();
    _darkSaveDebounce = Timer(const Duration(milliseconds: 280), () {
      unawaited(saveSettings());
    });
  }

  void updateDarkConfig(DarkWebConfig next, {bool liveApply = true, bool immediateSave = false}) {
    darkWebConfig = next;
    if (immediateSave) {
      _darkSaveDebounce?.cancel();
      unawaited(saveSettings());
    } else {
      _scheduleDarkConfigSave();
    }
    if (liveApply) {
      refreshDarkEngine();
    } else {
      notifyListeners();
    }
  }

  void resetDarkConfig() {
    darkWebConfig = DarkWebConfig.defaults.copyWith(siteRules: darkWebConfig.siteRules);
    unawaited(saveSettings());
    refreshDarkEngine();
    notify('Dark mode tuning reset');
  }

  Future<void> applyDarkEngineToTab(BrowserTab tab) async {
    final wv = webControllers[tab.id];
    if (wv == null || tab.isHome) return;
    final cfg = darkConfigJsonForTab(tab);
    final fastRes = await wv.evaluateJs(DarkEngine.fastApplyJs(cfg));
    if (fastRes.trim() != '1') {
      await wv.evaluateJs(DarkEngine.applyJs(cfg));
    }
  }

  void refreshDarkEngine() {
    _lastSiteProfileSig.clear();
    for (final tab in tabs) {
      if (tab.isHome || tab.isSleeping) continue;
      final on = isDarkWebFor(tab);
      webControllers[tab.id]?.setDarkWeb(
        on,
        configJson: darkConfigJsonForTab(tab),
        bgArgb: darkBgArgbForTab(tab),
      );
      unawaited(applyDarkEngineToTab(tab));
    }
    notifyListeners();
  }

  void toggleSiteAdblock(BrowserTab tab, bool enabled) {
    final h = hostOfUrl(tab.url);
    if (h.isEmpty) return;
    if (enabled) {
      siteAdblockOff.remove(h);
    } else {
      siteAdblockOff.add(h);
    }
    unawaited(saveSettings());
    webControllers[tab.id]?.setPrivacyFlags(
      adblock: enabled && adblock,
      popupGuard: popupGuard,
      stripTrackers: stripTrackers,
      adultFilter: adultFilter,
      httpsOnly: httpsOnly,
      videoDetect: videoDetect,
      pullToRefresh: pullToRefresh,
      autoHideToolbar: overlayToolbar && autoHideToolbar,
      sitePopupAllowed: sitePopupsAllowed.contains(h),
      backgroundPlay: backgroundPlay,
      useAurexPlayer: useAurexPlayer,
    );
    webControllers[tab.id]?.reload();
    notifyListeners();
  }

  String buildDynamicBootScriptFor(BrowserTab tab) {
    final floatingBottom = !barTop && overlayToolbar;
    return WebViewScripts.buildDynamicBootScript(
      desktopMode: isDesktopFor(tab),
      floatingBottomInset: floatingBottom,
      slowNet: networkAware && AurexPerfTier.instance.low,
      backgroundPlay: backgroundPlay,
      h264Lock: AurexPerfTier.instance.low,
      gpcEnabled: gpcEnabled,
      fingerprintShield: fingerprintShield,
    );
  }

  void pushPrivacyFlagsToAllTabs() {
    _lastSiteProfileSig.clear();
    for (final tab in tabs) {
      final h = hostOfUrl(tab.url);
      final wv = webControllers[tab.id];
      if (wv == null) continue;
      wv.setPrivacyFlags(
        adblock: isAdblockForHost(h),
        popupGuard: popupGuard,
        stripTrackers: stripTrackers,
        adultFilter: adultFilter,
        httpsOnly: httpsOnly,
        videoDetect: videoDetect,
        pullToRefresh: pullToRefresh,
        autoHideToolbar: overlayToolbar && autoHideToolbar,
        sitePopupAllowed: sitePopupsAllowed.contains(h),
        backgroundPlay: backgroundPlay,
        useAurexPlayer: useAurexPlayer,
        gpcEnabled: gpcEnabled,
        dnt: dnt,
        fingerprintShield: fingerprintShield,
        thirdPartyCookies: thirdPartyCookies,
        openInApps: openInApps,
        openInWebApps: openInWebApps,
      );
      wv.setDynamicBootScript(buildDynamicBootScriptFor(tab));
    }
    unawaited(saveSettings());
    notifyListeners();
  }

  Future<List<PageImageItem>> harvestPageImages(BrowserTab tab, {List<String> extraUrls = const []}) async {
    final wv = webControllers[tab.id];
    if (wv == null || tab.isHome) return const [];
    return ImageExtractor.harvestFromWebView(wv, tab.url, extraUrls: extraUrls);
  }

  static int _rankDetectedStream(DetectedStream s) => SmartMediaFilterEngine.scoreStream(s);

  void onStreamDetected(BrowserTab tab, DetectedStream stream) {
    if (stream.kind == 'YT_VID' || stream.kind == 'YT_AUD') {
      if (isBrowseFeedPage(tab.url)) return;
      final itag = Uri.tryParse(stream.url)?.queryParameters['itag'] ?? '';
      if (itag.isNotEmpty) {
        tab.ytCapturedStreams.removeWhere(
          (s) => s.kind == stream.kind && (Uri.tryParse(s.url)?.queryParameters['itag'] ?? '') == itag,
        );
      } else if (tab.ytCapturedStreams.any((s) => s.url == stream.url)) {
        return;
      }
      tab.ytCapturedStreams.insert(0, stream);
      if (tab.ytCapturedStreams.length > 24) tab.ytCapturedStreams.removeLast();
      mediaRevision.value++;
      _backfillWatchSnapshotFromTab(tab);
      return;
    }
    if (!SmartMediaFilterEngine.shouldAcceptStream(stream)) return;
    final existingIdx = tab.detectedStreams.indexWhere((s) => s.url == stream.url);
    if (existingIdx >= 0) {
      final old = tab.detectedStreams[existingIdx];
      final upgraded = DetectedStream(
        url: old.url,
        kind: stream.kind.isNotEmpty ? stream.kind : old.kind,
        sizeBytes: stream.sizeBytes > old.sizeBytes ? stream.sizeBytes : old.sizeBytes,
        referer: stream.referer.isNotEmpty ? stream.referer : old.referer,
        origin: stream.origin.isNotEmpty ? stream.origin : old.origin,
        ua: stream.ua.isNotEmpty ? stream.ua : old.ua,
        cookie: stream.cookie.isNotEmpty ? stream.cookie : old.cookie,
        inlinePlaylist: stream.inlinePlaylist.length > old.inlinePlaylist.length
            ? stream.inlinePlaylist
            : old.inlinePlaylist,
        audioUrl: stream.audioUrl.isNotEmpty ? stream.audioUrl : old.audioUrl,
      );
      if (upgraded.inlinePlaylist == old.inlinePlaylist &&
          upgraded.origin == old.origin &&
          upgraded.sizeBytes == old.sizeBytes &&
          upgraded.referer == old.referer) {
        return;
      }
      tab.detectedStreams[existingIdx] = upgraded;
      tab.detectedStreams.sort((a, b) => _rankDetectedStream(b).compareTo(_rankDetectedStream(a)));
      mediaRevision.value++;
      _backfillWatchSnapshotFromTab(tab);
      return;
    }
    tab.detectedStreams.insert(0, stream);
    tab.detectedStreams.sort((a, b) => _rankDetectedStream(b).compareTo(_rankDetectedStream(a)));
    if (tab.detectedStreams.length > 24) tab.detectedStreams.removeLast();
    mediaRevision.value++;
    _backfillWatchSnapshotFromTab(tab);
  }

  Future<void> clearDataOnExitAndFinish() async {
    final sp = await AurexPrefs.get();
    await sp.setBool('clrExitPending', false);
    if (clearOnExitHistory) {
      history.clear();
      recentSearches.clear();
      onlineWatchHistory.clear();
      await sp.remove('recentSearches_v1');
      await sp.remove('online_watch_v1');
      await NativeBridge.clearLocalResume();
      recentlyClosed.clear();
      await AurexBlobStore.remove('history_v1', legacyPrefs: sp);
      for (final c in webControllers.values) {
        await c.clearHistory();
      }
    }
    if (clearOnExitCache) {
      for (final c in webControllers.values) {
        await c.clearCache();
      }
    }
    if (clearOnExitCookies || clearOnExitCache) {
      await NativeBridge.clearCookiesAndCache(cookies: clearOnExitCookies, cache: clearOnExitCache);
    }
    await NativeBridge.exitApp();
  }

  Future<({bool ok, bool cancelled, String message, CloudAccount account})> signInGoogle() async {
    if (googleSigningIn) {
      return (ok: false, cancelled: true, message: '', account: cloudAccount);
    }
    googleSigningIn = true;
    _bumpSettings();
    notifyListeners();
    try {
      final res = await cloud.signIn();
      _profileRefreshAttempted = false;
      cloudAccount = res.account;
      if (!res.ok && !res.cancelled && res.message.isNotEmpty) {
        notify(res.message);
      }
      return res;
    } finally {
      googleSigningIn = false;
      _bumpSettings();
      notifyListeners();
    }
  }

  Future<void> signOutGoogle() async {
    await cloud.signOut();
    cloudAccount = CloudAccount.empty;
    notify('Signed out');
    _bumpSettings();
    notifyListeners();
  }

  bool _profileRefreshAttempted = false;
  Future<void> refreshGoogleProfileIfNeeded() async {
    if (_profileRefreshAttempted || !cloudAccount.connected) return;
    if (cloudAccount.name.isNotEmpty && cloudAccount.photoUrl.isNotEmpty) return;
    _profileRefreshAttempted = true;
    final updated = await cloud.refreshProfileIfNeeded();
    if (updated != null) { cloudAccount = updated; _bumpSettings(); notifyListeners(); }
  }

  String t(String english) => lang.t(english);
  String tf(String template, List<Object> args) => lang.tf(template, args);

  Map<String, dynamic> buildFullBackupSnapshot() {
    final normalTabs = tabs.where((t) => !t.incognito && !t.isHome).toList();
    final groupNameById = <int, String>{for (final g in tabGroups) g.id: g.name};
    return {
      'v': 5,
      'exportedAt': DateTime.now().millisecondsSinceEpoch,
      if (backupSyncSettings) 'settings': {
        'themeMode': themeMode,
        'defaultTextZoom': defaultTextZoom,
        'pureOled': pureOled,
        'glassStrength': glassStrength,
        'compactUi': compactUi,
        'dynamicIsland': dynamicIsland,
        'wallpaperId': wallpaperId,
        'wallpaperDim': wallpaperDim,
        'wallpaperBlur': wallpaperBlur,
        'accentColor': accentColorValue,
        'darkWeb': darkWeb,
        'darkWebConfig': darkWebConfig.toJson(),
        'barTop': barTop,
        'toolbarRows': toolbarRows,
        'toolbarLeft': toolbarLeft,
        'floatingSearchFab': floatingSearchFab,
        'autoHideToolbar': autoHideToolbar,
        'pullToRefresh': pullToRefresh,
        'swipeLinkTabSwitch': swipeLinkTabSwitch,
        'showHomeDate': showHomeDate,
        'showHomeClock': showHomeClock,
        'showHomeSites': showHomeSites,
        'showHomeFrequent': showHomeFrequent,
        'showRecent': showRecent,
        'swipeTabClose': swipeTabClose,
        'holdTabsNewTab': holdTabsNewTab,
        'holdBookmarkList': holdBookmarkList,
        'holdNewTabPrivate': holdNewTabPrivate,
        'holdMenuSettings': holdMenuSettings,
        'toolbarItems': toolbarItems,
        'searchEngine': searchEngineIndex,
        'dohProviderId': dohProviderId,
        'customDohUrl': customDohUrl,
        'adblock': adblock,
        'popupGuard': popupGuard,
        'stripTrackers': stripTrackers,
        'adultFilter': adultFilter,
        'httpsOnly': httpsOnly,
        'videoDetect': videoDetect,
        'alwaysBestQuality': alwaysBestQuality,
        'wifiOnlyDownloads': wifiOnlyDownloads,
        'downloadSpeedLimitKbps': downloadSpeedLimitKbps,
        'maxDownloadParts': maxDownloadParts,
        'maxConcurrentDownloads': maxConcurrentDownloads,
        'downloadScheduleMode': downloadScheduleMode,
        'sponsorBlock': sponsorBlock,
        'sponsorBlockShowSeekbar': sponsorBlockEngine.showSeekbar,
        'sponsorBlockShowToast': sponsorBlockEngine.showToast,
        'sponsorBlockSkipShorts': sponsorBlockEngine.skipShorts,
        'useAurexPlayer': useAurexPlayer,
        'backgroundPlay': backgroundPlay,
        'autoPip': autoPip,
        'lockPrivateTabs': lockPrivateTabs,
        'tabHibernationEnabled': tabHibernationEnabled,
        'customTabsEnabled': customTabsEnabled,
        'instantOpenLinks': instantOpenLinks,
        'autoDismissCookies': autoDismissCookies,
        'clearOnExitHistory': clearOnExitHistory,
        'clearOnExitCookies': clearOnExitCookies,
        'clearOnExitCache': clearOnExitCache,
        'appLang': lang.appLangChoice,
        'webLang': lang.webLangChoice,
        'tabViewMode': tabViewMode,
        'tabsBottom': tabsBottom,
        'quickTabCards': quickTabCards,
        'keepBackPageLoaded': keepBackPageLoaded,
        'autoCloseTabsDays': autoCloseTabsDays,
        'newTabMode': newTabMode,
        'newTabCustomUrl': newTabCustomUrl,
        'hapticsEnabled': hapticsEnabled,
        'hapticLevel': hapticLevel,
        'reducedMotion': reducedMotion,
        'overlayToolbar': overlayToolbar,
        'openInApps': openInApps,
        'openInWebApps': openInWebApps,
        'networkAware': networkAware,
        'fingerprintShield': fingerprintShield,
        'gpcEnabled': gpcEnabled,
        'dnt': dnt,
        'thirdPartyCookies': thirdPartyCookies,
        'permAutoResetDays': permAutoResetDays,
        'autoLandscape': autoLandscape,
        'defaultVideoQuality': defaultVideoQuality,
        'mediaFab': mediaFab,
        'saveOnlineVideoHistory': saveOnlineVideoHistory,
        'videoDownload': videoDownload,
        'pinnedMenuActions': pinnedMenuActions,
        'mediaShowInGallery': mediaShowInGallery,
        'miniPipWidthFrac': miniPipWidthFrac,
        'miniPipPosXFrac': miniPipPosXFrac,
        'miniPipPosYFrac': miniPipPosYFrac,
      },
      if (backupSyncSettings) 'sponsorBlockActions': {
        for (final e in sponsorBlockEngine.actions.entries) e.key: e.value.code,
      },
      if (backupSyncSettings && customSearchEngines.isNotEmpty)
        'customSearchEngines': customSearchEngines.map((e) => e.toJson()).toList(),
      if (backupSyncSettings && customFilterLists.isNotEmpty)
        'customFilterLists': customFilterLists.map((e) => e.toJson()).toList(),
      if (backupSyncSettings && siteDesktopOn.isNotEmpty) 'siteDesktopOn': siteDesktopOn.toList(),
      if (backupSyncSettings && siteDesktopOff.isNotEmpty) 'siteDesktopOff': siteDesktopOff.toList(),
      if (backupSyncSettings && siteDarkOn.isNotEmpty) 'siteDarkOn': siteDarkOn.toList(),
      if (backupSyncSettings && siteDarkOff.isNotEmpty) 'siteDarkOff': siteDarkOff.toList(),
      if (backupSyncSettings && siteAdblockOff.isNotEmpty) 'siteAdblockOff': siteAdblockOff.toList(),
      if (backupSyncSettings && sitePopupsAllowed.isNotEmpty) 'sitePopupsAllowed': sitePopupsAllowed.toList(),
      if (backupSyncSettings && sitePermissions.isNotEmpty) 'sitePermissions': sitePermissions,
      if (backupSyncSettings && favoriteMediaUris.isNotEmpty) 'favoriteMediaUris': favoriteMediaUris.toList(),
      if (backupSyncBookmarks) 'bookmarks': bookmarks.map((b) => b.toJson()).toList(),
      if (backupSyncBookmarks) 'privateBookmarks': privateBookmarks.map((b) => b.toJson()).toList(),
      if (backupSyncBookmarks) 'folders': bookmarkFolders,
      if (backupSyncHistory) 'history': history.take(250).map((h) => h.toJson()).toList(),
      if (backupSyncHistory && recentSearches.isNotEmpty) 'recentSearches': recentSearches.take(30).toList(),
      if (backupSyncHistory && onlineWatchHistory.isNotEmpty)
        'onlineWatchHistory': onlineWatchHistory.take(40).map((e) => e.toJson()).toList(),
      if (backupSyncTabs) 'tabGroups': tabGroups.map((g) => g.toJson()).toList(),
      if (backupSyncTabs) 'savedSessions': savedSessions.map((s) => s.toJson()).toList(),
      if (backupSyncTabs)
        'openTabs': normalTabs
            .map((t) => {
                  'url': t.url,
                  'title': t.title,
                  if (t.customTitle.isNotEmpty) 'customTitle': t.customTitle,
                  'pinned': t.pinned,
                  if (t.groupId != null && groupNameById.containsKey(t.groupId))
                    'groupName': groupNameById[t.groupId],
                })
            .toList(),
      if (backupSyncSettings) 'siteZoomMap': siteZoomMap,
      if (backupSyncSettings && siteUaPresetMap.isNotEmpty) 'siteUaPresetMap': siteUaPresetMap,
      if (backupSyncSettings && siteCustomUaMap.isNotEmpty) 'siteCustomUaMap': siteCustomUaMap,
      if (backupSyncSettings) 'siteDesktopMap': SiteDesktopPrefs.exportMap(),
      if (backupSyncSettings && distractions.totalPersistentCount > 0) 'distractions': distractions.exportBackupJson(),
      if (backupSyncSettings) 'videoPlaylists': videoPlaylists.map((p) => p.toJson()).toList(),
      if (backupSyncSettings) 'audioPlaylists': audioPlaylists.map((p) => p.toJson()).toList(),
    };
  }

  Future<RestoreSummary> applyFullBackupSnapshot(
    Map<String, dynamic> data, {
    BackupScope scope = const BackupScope(),
  }) async {
    var restoredSettings = false;
    var bookmarksRestored = 0;
    var historyRestored = 0;
    var tabsRestored = 0;
    final st = scope.includeSettings ? (data['settings'] as Map?) : null;
    if (st != null) {
      restoredSettings = true;
      if (st['mediaShowInGallery'] is bool) {
        mediaShowInGallery = st['mediaShowInGallery'] as bool;
        downloads.showInGallery = mediaShowInGallery;
        unawaited(MediaVisibilityPrefs.setEnabled(mediaShowInGallery));
      }
      if (st['miniPipWidthFrac'] is num) {
        miniPipWidthFrac = (st['miniPipWidthFrac'] as num).toDouble().clamp(0.0, 1.0);
      }
      if (st['miniPipPosXFrac'] is num) {
        miniPipPosXFrac = (st['miniPipPosXFrac'] as num).toDouble().clamp(0.0, 1.0);
      }
      if (st['miniPipPosYFrac'] is num) {
        miniPipPosYFrac = (st['miniPipPosYFrac'] as num).toDouble().clamp(0.0, 1.0);
      }
      themeMode = (st['themeMode'] as num?)?.toInt() ?? themeMode;
      defaultTextZoom = ((st['defaultTextZoom'] as num?)?.toInt() ?? defaultTextZoom).clamp(60, 200);
      pureOled = (st['pureOled'] as bool?) ?? pureOled;
      glassStrength = ((st['glassStrength'] as num?)?.toDouble() ?? glassStrength).clamp(0.0, 1.0);
      compactUi = (st['compactUi'] as bool?) ?? compactUi;
      dynamicIsland = (st['dynamicIsland'] as bool?) ?? dynamicIsland;
      wallpaperId = (st['wallpaperId'] as String?) ?? wallpaperId;
      wallpaperDim = ((st['wallpaperDim'] as num?)?.toDouble() ?? wallpaperDim).clamp(0.0, 0.75);
      wallpaperBlur = ((st['wallpaperBlur'] as num?)?.toDouble() ?? wallpaperBlur).clamp(0.0, 20.0);
      accentColorValue = (st['accentColor'] as num?)?.toInt() ?? accentColorValue;
      darkWeb = (st['darkWeb'] as bool?) ?? darkWeb;
      if (st['darkWebConfig'] is Map) {
        darkWebConfig = DarkWebConfig.fromJson(Map<String, dynamic>.from(st['darkWebConfig'] as Map));
      }
      barTop = (st['barTop'] as bool?) ?? barTop;
      toolbarRows = ((st['toolbarRows'] as num?)?.toInt() ?? toolbarRows).clamp(1, 2);
      toolbarLeft = ((st['toolbarLeft'] as num?)?.toInt() ?? toolbarLeft).clamp(0, kToolbarMaxItems);
      floatingSearchFab = (st['floatingSearchFab'] as bool?) ?? floatingSearchFab;
      autoHideToolbar = (st['autoHideToolbar'] as bool?) ?? autoHideToolbar;
      pullToRefresh = (st['pullToRefresh'] as bool?) ?? pullToRefresh;
      swipeLinkTabSwitch = (st['swipeLinkTabSwitch'] as bool?) ?? swipeLinkTabSwitch;
      showHomeDate = (st['showHomeDate'] as bool?) ?? showHomeDate;
      showHomeClock = (st['showHomeClock'] as bool?) ?? showHomeClock;
      showHomeSites = (st['showHomeSites'] as bool?) ?? showHomeSites;
      showHomeFrequent = (st['showHomeFrequent'] as bool?) ?? showHomeFrequent;
      showRecent = (st['showRecent'] as bool?) ?? showRecent;
      swipeTabClose = (st['swipeTabClose'] as bool?) ?? swipeTabClose;
      holdTabsNewTab = (st['holdTabsNewTab'] as bool?) ?? holdTabsNewTab;
      holdBookmarkList = (st['holdBookmarkList'] as bool?) ?? holdBookmarkList;
      holdNewTabPrivate = (st['holdNewTabPrivate'] as bool?) ?? holdNewTabPrivate;
      holdMenuSettings = (st['holdMenuSettings'] as bool?) ?? holdMenuSettings;
      final tb = st['toolbarItems'];
      if (tb is List) {
        toolbarItems = _normalizeToolbarItems(tb.map((e) => e.toString()));
      }
      searchEngineIndex = (st['searchEngine'] as num?)?.toInt() ?? searchEngineIndex;
      dohProviderId = ((st['dohProviderId'] as num?)?.toInt() ?? dohProviderId).clamp(0, DnsEngine.providers.length - 1);
      customDohUrl = (st['customDohUrl'] as String?) ?? customDohUrl;
      adblock = (st['adblock'] as bool?) ?? adblock;
      popupGuard = (st['popupGuard'] as bool?) ?? popupGuard;
      stripTrackers = (st['stripTrackers'] as bool?) ?? stripTrackers;
      adultFilter = (st['adultFilter'] as bool?) ?? adultFilter;
      httpsOnly = (st['httpsOnly'] as bool?) ?? httpsOnly;
      videoDetect = (st['videoDetect'] as bool?) ?? videoDetect;
      alwaysBestQuality = (st['alwaysBestQuality'] as bool?) ?? alwaysBestQuality;
      wifiOnlyDownloads = (st['wifiOnlyDownloads'] as bool?) ?? wifiOnlyDownloads;
      downloadSpeedLimitKbps = (st['downloadSpeedLimitKbps'] as num?)?.toInt() ?? downloadSpeedLimitKbps;
      maxDownloadParts = ((st['maxDownloadParts'] as num?)?.toInt() ?? maxDownloadParts).clamp(0, 32);
      maxConcurrentDownloads = ((st['maxConcurrentDownloads'] as num?)?.toInt() ?? maxConcurrentDownloads).clamp(1, 5);
      downloadScheduleMode = ((st['downloadScheduleMode'] as num?)?.toInt() ?? downloadScheduleMode).clamp(0, 2);
      sponsorBlock = (st['sponsorBlock'] as bool?) ?? sponsorBlock;
      sponsorBlockEngine.enabled = sponsorBlock;
      if (st['sponsorBlockShowSeekbar'] is bool) sponsorBlockEngine.showSeekbar = st['sponsorBlockShowSeekbar'] as bool;
      if (st['sponsorBlockShowToast'] is bool) sponsorBlockEngine.showToast = st['sponsorBlockShowToast'] as bool;
      if (st['sponsorBlockSkipShorts'] is bool) sponsorBlockEngine.skipShorts = st['sponsorBlockSkipShorts'] as bool;
      useAurexPlayer = (st['useAurexPlayer'] as bool?) ?? useAurexPlayer;
      backgroundPlay = (st['backgroundPlay'] as bool?) ?? backgroundPlay;
      autoPip = (st['autoPip'] as bool?) ?? autoPip;
      lockPrivateTabs = (st['lockPrivateTabs'] as bool?) ?? lockPrivateTabs;
      tabHibernationEnabled = (st['tabHibernationEnabled'] as bool?) ?? tabHibernationEnabled;
      customTabsEnabled = (st['customTabsEnabled'] as bool?) ?? customTabsEnabled;
      instantOpenLinks = (st['instantOpenLinks'] as bool?) ?? instantOpenLinks;
      autoDismissCookies = (st['autoDismissCookies'] as bool?) ?? autoDismissCookies;
      clearOnExitHistory = (st['clearOnExitHistory'] as bool?) ?? clearOnExitHistory;
      clearOnExitCookies = (st['clearOnExitCookies'] as bool?) ?? clearOnExitCookies;
      clearOnExitCache = (st['clearOnExitCache'] as bool?) ?? clearOnExitCache;
      if (st['appLang'] is String) lang.appLangChoice = st['appLang'] as String;
      if (st['webLang'] is String) lang.webLangChoice = st['webLang'] as String;
      tabViewMode = ((st['tabViewMode'] as num?)?.toInt() ?? tabViewMode).clamp(0, 1);
      tabsBottom = (st['tabsBottom'] as bool?) ?? tabsBottom;
      quickTabCards = (st['quickTabCards'] as bool?) ?? quickTabCards;
      keepBackPageLoaded = (st['keepBackPageLoaded'] as bool?) ?? keepBackPageLoaded;
      autoCloseTabsDays = (st['autoCloseTabsDays'] as num?)?.toInt() ?? autoCloseTabsDays;
      newTabMode = ((st['newTabMode'] as num?)?.toInt() ?? newTabMode).clamp(0, 2);
      newTabCustomUrl = (st['newTabCustomUrl'] as String?) ?? newTabCustomUrl;
      hapticsEnabled = (st['hapticsEnabled'] as bool?) ?? hapticsEnabled;
      hapticLevel = ((st['hapticLevel'] as num?)?.toInt() ?? hapticLevel).clamp(0, 3);
      reducedMotion = (st['reducedMotion'] as bool?) ?? reducedMotion;
      overlayToolbar = (st['overlayToolbar'] as bool?) ?? overlayToolbar;
      openInApps = (st['openInApps'] as bool?) ?? openInApps;
      openInWebApps = (st['openInWebApps'] as bool?) ?? openInWebApps;
      networkAware = (st['networkAware'] as bool?) ?? networkAware;
      fingerprintShield = (st['fingerprintShield'] as bool?) ?? fingerprintShield;
      gpcEnabled = (st['gpcEnabled'] as bool?) ?? gpcEnabled;
      dnt = (st['dnt'] as bool?) ?? dnt;
      thirdPartyCookies = (st['thirdPartyCookies'] as bool?) ?? thirdPartyCookies;
      permAutoResetDays = (st['permAutoResetDays'] as num?)?.toInt() ?? permAutoResetDays;
      autoLandscape = (st['autoLandscape'] as bool?) ?? autoLandscape;
      defaultVideoQuality = (st['defaultVideoQuality'] as num?)?.toInt() ?? defaultVideoQuality;
      mediaFab = (st['mediaFab'] as bool?) ?? mediaFab;
      saveOnlineVideoHistory = (st['saveOnlineVideoHistory'] as bool?) ?? saveOnlineVideoHistory;
      videoDownload = (st['videoDownload'] as bool?) ?? videoDownload;
      if (st['pinnedMenuActions'] is List) {
        pinnedMenuActions = (st['pinnedMenuActions'] as List).map((e) => e.toString()).where((id) => MenuAction.byId(id) != null).toList();
      }
      HapticsEngine.configure(isEnabled: hapticsEnabled, level: hapticLevel);
      AurexPerfTier.instance.applyReducedMotion(reducedMotion);
    }

    final portable = data['portable'] is Map ? Map<String, dynamic>.from(data['portable'] as Map) : const <String, dynamic>{};

    if (scope.includeSettings) {
      final sbActs = data['sponsorBlockActions'] as Map?;
      if (sbActs != null) {
        sbActs.forEach((k, v) {
          if (k is String && v is String) sponsorBlockEngine.actions[k] = SbAction.fromCode(v);
        });
      }
      await sponsorBlockEngine.save();
      final zm = data['siteZoomMap'] as Map?;
      if (zm != null) {
        zm.forEach((k, v) {
          if (k is String && v is num) siteZoomMap[k] = v.toInt().clamp(60, 200);
        });
      }
      final uam = data['siteUaPresetMap'] as Map?;
      if (uam != null) {
        uam.forEach((k, v) {
          if (k is String && v is String && v.trim().isNotEmpty) siteUaPresetMap[k] = v.trim();
        });
      }
      final cuam = data['siteCustomUaMap'] as Map?;
      if (cuam != null) {
        cuam.forEach((k, v) {
          if (k is String && v is String && v.trim().isNotEmpty) siteCustomUaMap[k] = v.trim();
        });
      }
      final sdm = data['siteDesktopMap'] as Map?;
      if (sdm != null) {
        await SiteDesktopPrefs.importMap(sdm);
      }
      void absorbHostSet(String key, Set<String> target) {
        final raw = data[key];
        if (raw is List) {
          for (final item in raw) {
            final h = item.toString().trim();
            if (h.isNotEmpty) target.add(h);
          }
        }
      }
      absorbHostSet('siteDesktopOn', siteDesktopOn);
      absorbHostSet('siteDesktopOff', siteDesktopOff);
      absorbHostSet('siteDarkOn', siteDarkOn);
      absorbHostSet('siteDarkOff', siteDarkOff);
      absorbHostSet('siteAdblockOff', siteAdblockOff);
      absorbHostSet('sitePopupsAllowed', sitePopupsAllowed);
      final spm = data['sitePermissions'] as Map?;
      if (spm != null) {
        spm.forEach((k, v) {
          if (k is String && v is num) sitePermissions[k] = v.toInt();
        });
      }
      final rawEng = data['customSearchEngines'];
      if (rawEng is List) {
        final existingUrls = customSearchEngines.map((e) => e.searchUrl).toSet();
        for (final item in rawEng.whereType<Map>()) {
          final se = SearchEngine.fromJson(Map<String, dynamic>.from(item));
          if (se.searchUrl.startsWith('http') && existingUrls.add(se.searchUrl)) {
            customSearchEngines.add(se);
          }
        }
      }
      final rawFl = data['customFilterLists'];
      if (rawFl is List) {
        final existingFl = customFilterLists.map((e) => e.url).toSet();
        for (final item in rawFl.whereType<Map>()) {
          final fl = CustomFilterList.fromJson(Map<String, dynamic>.from(item));
          if (fl.url.startsWith('http') && existingFl.add(fl.url)) {
            customFilterLists.add(fl);
          }
        }
      }
      final favs = data['favoriteMediaUris'];
      if (favs is List) {
        for (final u in favs) {
          final s = u.toString().trim();
          if (s.isNotEmpty) favoriteMediaUris.add(s);
        }
      }
      if (data['distractions'] != null) {
        await distractions.importBackupJson(data['distractions']);
      }
      for (final isVid in [true, false]) {
        final rawPls = (data[isVid ? 'videoPlaylists' : 'audioPlaylists'] as List?) ?? const [];
        final target = isVid ? videoPlaylists : audioPlaylists;
        final existingIds = target.map((e) => e.id).toSet();
        for (final raw in rawPls.whereType<Map>()) {
          final pl = MediaPlaylist.fromJson(Map<String, dynamic>.from(raw));
          if (pl.id.isNotEmpty && existingIds.add(pl.id)) target.add(pl);
        }
      }
      unawaited(_persistMediaPlaylists());
    }

    if (scope.includeBookmarks) {
      final fList = (data['folders'] as List?) ?? const [];
      for (final f in fList.map((e) => e.toString())) {
        if (f.isNotEmpty && !bookmarkFolders.contains(f)) bookmarkFolders.add(f);
      }

      final bms = (data['bookmarks'] as List?) ?? (portable['bookmarks'] as List?) ?? const [];
      final existingUrls = bookmarks.map((b) => b.url).toSet();
      for (final raw in bms.whereType<Map>()) {
        final b = Bookmark.fromJson(Map<String, dynamic>.from(raw));
        if (b.url.isNotEmpty && existingUrls.add(b.url)) {
          bookmarks.add(b);
          bookmarksRestored++;
          if (b.folder.isNotEmpty && !bookmarkFolders.contains(b.folder)) bookmarkFolders.add(b.folder);
        }
      }

      final pBms = (data['privateBookmarks'] as List?) ?? const [];
      final existingPriv = privateBookmarks.map((b) => b.url).toSet();
      for (final raw in pBms.whereType<Map>()) {
        final b = Bookmark.fromJson(Map<String, dynamic>.from(raw));
        if (b.url.isNotEmpty && existingPriv.add(b.url)) {
          privateBookmarks.add(b);
          bookmarksRestored++;
        }
      }
    }

    if (scope.includeHistory) {
      final hist = (data['history'] as List?) ?? (portable['history'] as List?) ?? const [];
      final existingHist = history.map((h) => h.url).toSet();
      for (final raw in hist.whereType<Map>()) {
        final h = HistoryEntry.fromJson(Map<String, dynamic>.from(raw));
        if (h.url.isNotEmpty && existingHist.add(h.url)) {
          history.add(h);
          historyRestored++;
        }
      }
      final rawSearches = data['recentSearches'];
      if (rawSearches is List) {
        final existingLow = recentSearches.map((s) => s.toLowerCase()).toSet();
        for (final s in rawSearches) {
          final q = s.toString().trim();
          if (q.isNotEmpty && existingLow.add(q.toLowerCase()) && recentSearches.length < 30) {
            recentSearches.add(q);
          }
        }
      }
      final rawWatch = data['onlineWatchHistory'];
      if (rawWatch is List) {
        for (final raw in rawWatch.whereType<Map>()) {
          final item = OnlineWatchItem.fromJson(Map<String, dynamic>.from(raw));
          if (item.pageUrl.isNotEmpty) {
            onlineWatchHistory.add(item);
          }
        }
        _dedupeOnlineHistoryList(onlineWatchHistory);
        if (onlineWatchHistory.length > 40) {
          onlineWatchHistory.removeRange(40, onlineWatchHistory.length);
        }
      }
    }

    if (scope.includeTabs) {
      final tgs = (data['tabGroups'] as List?) ?? const [];
      final existingGroupNames = tabGroups.map((g) => g.name.toLowerCase()).toSet();
      for (final raw in tgs.whereType<Map>()) {
        final g = TabGroup.fromJson(Map<String, dynamic>.from(raw));
        if (g.name.isNotEmpty && existingGroupNames.add(g.name.toLowerCase())) {
          tabGroups.add(TabGroup(id: _nextGroupId++, name: g.name, colorValue: g.colorValue, icon: g.icon));
        }
      }
      final groupIdByLowerName = <String, int>{for (final g in tabGroups) g.name.toLowerCase(): g.id};

      final sess = (data['savedSessions'] as List?) ?? const [];
      final existingSessIds = savedSessions.map((s) => s.id).toSet();
      for (final raw in sess.whereType<Map>()) {
        final s = SavedSession.fromJson(Map<String, dynamic>.from(raw));
        if (s.tabs.isNotEmpty && existingSessIds.add(s.id)) savedSessions.add(s);
      }

      final openTs = (data['openTabs'] as List?) ?? (portable['tabs'] as List?) ?? const [];
      final existingOpenUrls = tabs.where((t) => !t.incognito && !t.isHome).map((t) => t.url).toSet();
      for (final raw in openTs.whereType<Map>()) {
        final u = ((raw['url'] as String?) ?? '').trim();
        if (u.startsWith('http') && existingOpenUrls.add(u)) {
          final gName = ((raw['groupName'] as String?) ?? '').trim().toLowerCase();
          final nt = BrowserTab(
            id: _nextTabId++,
            url: u,
            title: ((raw['title'] as String?) ?? '').trim(),
            customTitle: ((raw['customTitle'] as String?) ?? '').trim(),
            pinned: (raw['pinned'] as bool?) ?? false,
            groupId: gName.isNotEmpty ? groupIdByLowerName[gName] : null,
            isSleeping: true,
          );
          tabs.add(nt);
          tabsRestored++;
        }
      }
      unawaited(_persistSession());
    }

    await saveSettings(immediate: true);
    await lang.save();
    themeRevision.value++;
    await _persistBookmarks();
    await _persistHistory();
    await _persistOnlineWatchHistory();
    await _persistSavedSessions();
    if (scope.includeSettings) {
      DnsEngine.instance.configure(dohProviderId, customDohUrl);
      unawaited(NativeBridge.configureDoh(dohProviderId, customDohUrl));
      unawaited(NativeBridge.setDynamicIsland(dynamicIsland));
      if (adultFilter) unawaited(AdultFilterEngine.instance.init());
      if (customFilterLists.isNotEmpty) unawaited(refreshCustomFilterLists());
      refreshDarkEngine();
      refreshSponsorBlockOnOpenTabs();
    }
    pushPrivacyFlagsToAllTabs();
    applyWebsiteLanguageToTabs();
    _bumpTabs();
    notifyListeners();
    return RestoreSummary(
      restoredSettings: restoredSettings,
      bookmarksRestored: bookmarksRestored,
      historyRestored: historyRestored,
      tabsRestored: tabsRestored,
    );
  }

  Future<void> backupToDrive() async {
    notify('Backing up to Google Drive…');
    final res = await cloud.backupNow(buildFullBackupSnapshot());
    cloudAccount = await cloud.readAccount();
    notify(res.message);
    _bumpSettings();
    notifyListeners();
  }

  Future<void> setCloudAutoBackup(bool on) async {
    await cloud.setAutoBackup(on);
    cloudAccount = await cloud.readAccount();
    notify(on ? 'Automatic Drive backup on' : 'Automatic Drive backup off');
    _bumpSettings();
    notifyListeners();
  }

  Future<void> setCloudAutoBackupFreq(int freq) async {
    await cloud.setAutoBackupFreq(freq);
    cloudAccount = await cloud.readAccount();
    notify('Auto-backup · ${CloudAccount.autoFreqLabel(cloudAccount.autoBackupFreq)}');
    _bumpSettings();
    notifyListeners();
  }

  Future<void> syncCloudMeta() async {
    cloudAccount = await cloud.syncCloudBackupMeta();
    _bumpSettings();
    notifyListeners();
  }

  Future<void> maybeRunScheduledBackup() async {
    final ran = await cloud.maybeRunAutoBackup(buildFullBackupSnapshot);
    if (ran) {
      cloudAccount = await cloud.readAccount();
      _bumpSettings();
      notifyListeners();
    }
  }

  Future<({bool ok, Map<String, dynamic>? data, BackupManifest? manifest, String message})> fetchCloudBackupPreview() async {
    notify('Downloading encrypted .axb backup…');
    return cloud.restoreBackup();
  }

  Future<void> restoreFromDrive({BackupScope scope = const BackupScope()}) async {
    notify('Restoring encrypted backup…');
    final res = await cloud.restoreBackup();
    if (!res.ok || res.data == null) {
      notify(res.message);
      return;
    }
    final summary = await applyFullBackupSnapshot(res.data!, scope: scope);
    notify(summary.summaryText());
  }

  Future<void> deleteCloudBackup() async {
    final res = await cloud.deleteCloudBackup();
    cloudAccount = await cloud.readAccount();
    notify(res.message);
    _bumpSettings();
    notifyListeners();
  }

  Future<void> exportLocalBackupFile({String passphrase = ''}) async {
    notify('Encrypting .axb backup…');
    final bytes = await cloud.encryptLocalBackup(buildFullBackupSnapshot(), passphrase: passphrase);
    final now = DateTime.now();
    final stamp = '${now.year}${now.month.toString().padLeft(2, '0')}${now.day.toString().padLeft(2, '0')}';
    final res = await NativeBridge.exportLocalBackup(bytes, 'Aurex_Backup_$stamp.axb');
    if (res['ok'] == true) {
      await cloud.recordLocalBackupSuccess();
      cloudAccount = await cloud.readAccount();
      notify('Exported .axb backup');
      _bumpSettings();
      notifyListeners();
    } else {
      notify((res['error'] as String?) ?? 'Export cancelled');
    }
  }

  Future<({bool ok, bool needsPassphrase, Uint8List? rawBytes, BackupManifest? manifest, String message})> pickAndImportLocalBackup({
    Uint8List? preloadedBytes,
    String passphrase = '',
    BackupScope scope = const BackupScope(),
    bool previewOnly = false,
  }) async {
    Uint8List? bytes = preloadedBytes;
    if (bytes == null) {
      final pick = await NativeBridge.importLocalBackup();
      if (pick['ok'] != true || pick['bytes'] is! Uint8List) {
        return (
          ok: false,
          needsPassphrase: false,
          rawBytes: null,
          manifest: null,
          message: (pick['error'] as String?) ?? 'Import cancelled',
        );
      }
      bytes = pick['bytes'] as Uint8List;
    }
    final dec = await cloud.decryptLocalBackup(bytes, passphrase: passphrase, email: cloudAccount.email);
    if (dec.needsPassphrase && dec.data == null) {
      return (
        ok: false,
        needsPassphrase: true,
        rawBytes: bytes,
        manifest: null,
        message: passphrase.isEmpty ? 'Enter backup passphrase' : 'Incorrect passphrase',
      );
    }
    if (dec.data == null) {
      return (
        ok: false,
        needsPassphrase: false,
        rawBytes: null,
        manifest: null,
        message: 'Invalid or corrupted .axb backup file',
      );
    }
    if (previewOnly) {
      return (ok: true, needsPassphrase: false, rawBytes: bytes, manifest: dec.manifest, message: 'Ready to restore');
    }
    final summary = await applyFullBackupSnapshot(dec.data!, scope: scope);
    notify(summary.summaryText());
    return (ok: true, needsPassphrase: false, rawBytes: null, manifest: dec.manifest, message: summary.summaryText());
  }

  Future<void> setAppLanguage(String code) async {
    lang.appLangChoice = code;
    await lang.save();
    notifyThemeChanged();
    notify('Language: ${code == "auto" ? "Auto (${lang.effectiveAppLang.nativeName})" : lang.effectiveAppLang.nativeName}');
    await _translateAvailableUpdateIfNeeded();
    notifyListeners();
  }

  Future<void> setWebsiteLanguage(String code) async {
    lang.webLangChoice = code;
    await lang.save();
    applyWebsiteLanguageToTabs();
    notify('Website language updated');
    _bumpSettings();
    notifyListeners();
  }

  void applyWebsiteLanguageToTabs() {
    final tag = lang.effectiveWebTag;
    for (final ctrl in webControllers.values) {
      ctrl.setWebsiteLanguage(tag);
    }
  }

  Future<void> refreshCacheSize() async {
    cacheSizeBytes = await AurexCacheManager.cacheSizeBytes();
    _bumpSettings();
    notifyListeners();
  }

  Future<void> clearAllCacheNow() async {
    for (final c in webControllers.values) {
      await c.clearCache();
    }
    await AurexCacheManager.cleanSmart();
    await NativeBridge.clearCookiesAndCache(cookies: false, cache: true);
    await refreshCacheSize();
    notify('Browser cache cleared');
  }

  Future<void> _translateAvailableUpdateIfNeeded() async {
    final u = availableUpdate;
    if (u == null || u.notes.isEmpty) {
      translatedUpdateNotes = '';
      return;
    }
    translatedUpdateNotes = await lang.translateDynamicBlock(u.notes, cacheKey: 'upd_${u.version}');
    _bumpSettings();
    notifyListeners();
  }

  Future<void> setAutoUpdateCheck(bool on) async {
    autoUpdateCheck = on;
    await UpdaterService.setAutoCheckEnabled(on);
    _bumpSettings();
    notifyListeners();
  }

  Future<void> _checkUpdatesQuietly() async {
    autoUpdateCheck = await UpdaterService.isAutoCheckEnabled();
    final cachedInfo = await UpdaterService.cached();
    if (cachedInfo != null) {
      availableUpdate = cachedInfo;
      updateStatusText = 'v${cachedInfo.version} available';
      unawaited(_translateAvailableUpdateIfNeeded());
      _bumpSettings();
      notifyListeners();
    }
    if (!await UpdaterService.shouldRunQuietCheck()) return;
    final res = await UpdaterService.checkReleases();
    if (res.status == UpdateCheckStatus.available && res.info != null) {
      availableUpdate = res.info;
      updateStatusText = 'v${res.info!.version} available';
      unawaited(_translateAvailableUpdateIfNeeded());
      _bumpSettings();
      notifyListeners();
    } else if (res.status == UpdateCheckStatus.upToDate) {
      availableUpdate = null;
      updateStatusText = 'Up to date';
      _bumpSettings();
      notifyListeners();
    }
  }

  Future<void> checkUpdatesManual() async {
    if (updateChecking) return;
    updateChecking = true;
    notify('Checking for updates…');
    _bumpSettings();
    notifyListeners();
    final res = await UpdaterService.checkReleases();
    updateChecking = false;
    if (res.status == UpdateCheckStatus.available && res.info != null) {
      availableUpdate = res.info;
      updateStatusText = 'v${res.info!.version} available';
      unawaited(_translateAvailableUpdateIfNeeded());
    } else if (res.status == UpdateCheckStatus.upToDate) {
      availableUpdate = null;
      updateStatusText = 'Up to date';
      notify('Aurex Browser ${UpdaterService.currentVersion} is up to date');
    } else {
      updateStatusText = "Couldn't check";
      notify("Couldn't check for updates");
    }
    _bumpSettings();
    notifyListeners();
  }


  BlockCategory _blockCategoryFromKey(String category) => switch (category) {
        'tracker' => BlockCategory.tracker,
        'popup' => BlockCategory.popup,
        'adult' || 'badware' => BlockCategory.badware,
        _ => BlockCategory.ad,
      };

  void _bumpBlockedBucket(String category, String domain, String pageHost, int count) {
    if (count <= 0) return;
    totalBlocked += count;
    switch (category) {
      case 'tracker':
        trackersBlocked += count;
        break;
      case 'popup':
        popupsBlocked += count;
        break;
      case 'adult':
      case 'badware':
        adultBlocked += count;
        break;
      default:
        adsBlocked += count;
    }
    privacyStats.record(domain, pageHost, _blockCategoryFromKey(category), count: count, notify: false);
    final raw = domain.isNotEmpty ? domain : pageHost;
    if (raw.isNotEmpty) {
      final d = raw.toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
      if (d.isNotEmpty) {
        blockedByDomain[d] = (blockedByDomain[d] ?? 0) + count;
      }
    }
  }

  void recordBlockedEvent(
    BrowserTab tab,
    int tabCount,
    String category,
    String domain, {
    List<Map<String, dynamic>> events = const [],
  }) {
    final prevTabCount = tab.blockedOnTab;
    final diff = tabCount - prevTabCount;
    tab.blockedOnTab = tabCount;
    final fallbackPageHost = hostOfUrl(tab.url);
    var changed = false;
    if (events.isNotEmpty) {
      for (final ev in events) {
        final evCat = (ev['category'] as String?) ?? category;
        final evDom = (ev['domain'] as String?) ?? '';
        final evPage = (ev['pageHost'] as String?) ?? '';
        _bumpBlockedBucket(evCat, evDom, evPage.isNotEmpty ? evPage : fallbackPageHost, 1);
      }
      // Only add overflow remainder when the 64-event Kotlin batch cap was hit,
      // preventing inflated counts if stats were reset while a tab stayed open.
      if (events.length >= 64 && diff > events.length) {
        _bumpBlockedBucket(category, domain, fallbackPageHost, diff - events.length);
      }
      changed = true;
    } else if (diff > 0) {
      _bumpBlockedBucket(category, domain, fallbackPageHost, diff);
      changed = true;
    }
    if (changed) {
      privacyStats.notifyBatchComplete();
      _scheduleBlockedCounterFlush();
    }
    blockedRevision.value++;
  }

  void resetPrivacyStats() {
    totalBlocked = 0;
    adsBlocked = 0;
    trackersBlocked = 0;
    popupsBlocked = 0;
    adultBlocked = 0;
    blockedByDomain.clear();
    for (final t in tabs) {
      t.blockedOnTab = 0;
    }
    unawaited(privacyStats.reset());
    unawaited(saveSettings());
    blockedRevision.value++;
    notify('Privacy stats reset');
    notifyListeners();
  }

  bool isPopupAllowedForHost(String host) => host.isNotEmpty && sitePopupsAllowed.contains(host);

  void toggleSitePopups(BrowserTab tab, bool allow) {
    final h = hostOfUrl(tab.url);
    if (h.isEmpty) return;
    if (allow) {
      sitePopupsAllowed.add(h);
    } else {
      sitePopupsAllowed.remove(h);
    }
    pushPrivacyFlagsToAllTabs();
    notify(allow ? 'Popups allowed on $h' : 'Popups blocked on $h');
  }

  void restoreSiteException(String host) {
    final h = host.trim().toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (h.isEmpty) return;
    siteAdblockOff.remove(h);
    sitePopupsAllowed.remove(h);
    unawaited(sitePrivacyStore.setAdblockOff(h, false));
    pushPrivacyFlagsToAllTabs();
    blockedRevision.value++;
    notify('Protection restored for $h');
  }

  // ── Per-Site Permissions (0 = Ask, 1 = Allow, 2 = Block) ──────────────────
  int getSitePermission(String host, String kind) => sitePermissions['$host|$kind'] ?? 0;

  void setSitePermission(String host, String kind, int state) {
    if (host.isEmpty) return;
    if (state == 0) {
      sitePermissions.remove('$host|$kind');
    } else {
      sitePermissions['$host|$kind'] = state;
    }
    final pk = PermKind.fromKey(kind);
    if (pk != null) unawaited(sitePrivacyStore.setPermission(host, pk, state));
    unawaited(saveSettings());
    notifyListeners();
  }

  void clearAllSitePermissions() {
    sitePermissions.clear();
    unawaited(sitePrivacyStore.clearAllPermissions());
    unawaited(saveSettings());
    notify('All site permissions cleared');
    notifyListeners();
  }

  void resetSitePermissionsForHost(String host) {
    final norm = SitePrivacyStore.norm(host);
    sitePermissions.removeWhere((k, _) => k.startsWith('$host|') || (norm.isNotEmpty && k.startsWith('$norm|')));
    unawaited(sitePrivacyStore.resetSitePermissions(host));
    unawaited(saveSettings());
    notify('Permissions reset for $host');
    notifyListeners();
  }

  void handleIncomingSitePermission(BrowserTab tab, String host, List<String> kinds) {
    if (kinds.isEmpty) return;
    final states = kinds.map((k) => getSitePermission(host, k)).toList();
    if (states.any((st) => st == 2)) {
      webControllers[tab.id]?.resolveSitePermission(false);
      return;
    }
    if (states.every((st) => st == 1)) {
      webControllers[tab.id]?.resolveSitePermission(true);
      return;
    }
    sitePermRequest = SitePermRequestData(tabId: tab.id, host: host, kinds: kinds);
    notifyListeners();
  }

  void resolveSitePermPrompt({required bool allow, required bool remember}) {
    final req = sitePermRequest;
    if (req == null) return;
    sitePermRequest = null;
    if (remember && req.host.isNotEmpty) {
      for (final k in req.kinds) {
        setSitePermission(req.host, k, allow ? 1 : 2);
      }
    }
    webControllers[req.tabId]?.resolveSitePermission(allow);
    notifyListeners();
  }



  // ── SSL & JS Dialogs ──────────────────────────────────────────────────────
  void showSslWarning(BrowserTab tab, String host, String url, String reason) {
    sslWarning = SslWarningData(tabId: tab.id, host: host, url: url, reason: reason);
    notifyListeners();
  }

  void resolveSslWarning(bool proceed) {
    final w = sslWarning;
    if (w == null) return;
    sslWarning = null;
    webControllers[w.tabId]?.resolveSslError(proceed);
    notifyListeners();
  }

  void showJsDialog(BrowserTab tab, String kind, String title, String message, String defaultValue) {
    jsDialog = JsDialogData(tabId: tab.id, kind: kind, title: title, message: message, defaultValue: defaultValue);
    notifyListeners();
  }

  void resolveJsDialog(bool ok, {String text = ''}) {
    final d = jsDialog;
    if (d == null) return;
    jsDialog = null;
    webControllers[d.tabId]?.resolveJsDialog(ok, text: text);
    notifyListeners();
  }


  // ── Part 3: Private Biometric Lock, Split Screen, Saved Sessions, Hibernation, TTS, Library Bulk ──

  Future<bool> requirePrivateUnlock({String title = 'Unlock Private Mode'}) async {
    if (!lockPrivateTabs || privateUnlocked) return true;
    final ok = await DeviceAuthEngine.verify(
      title: title,
      subtitle: 'Use fingerprint, face, or PIN to access private tabs & bookmarks',
    );
    if (ok) {
      privateUnlocked = true;
      _bumpTabs();
      notifyListeners();
    }
    return ok;
  }

  Future<void> openPrivateTabGuarded({String url = ''}) async {
    final ok = await requirePrivateUnlock();
    if (!ok) {
      notify('Private access cancelled');
      return;
    }
    openNewTab(url: url, incognito: true, select: true);
  }

  /// Displays the full-screen Liquid Glass Adult Content Blocked shield on [tab].
  void showAdultBlockedScreen(BrowserTab tab, String host, String url) {
    final cleanHost = host.trim().isNotEmpty ? host.trim() : hostOfUrl(url);
    final cleanUrl = url.trim().isNotEmpty ? url.trim() : tab.url;
    recordBlockedEvent(tab, tab.blockedOnTab + 1, 'adult', cleanHost);
    tab.adultBlockedHost = cleanHost.isNotEmpty ? cleanHost : 'Restricted site';
    tab.adultBlockedUrl = cleanUrl;
    tab.pageErrorMessage = null;
    tab.progress = 1.0;
    _bumpTabs();
    notifyListeners();
  }

  /// Prompts for OS Biometrics / Device PIN to unlock the blocked adult site for this session.
  Future<bool> unlockAdultSiteForSession(BrowserTab tab) async {
    final targetUrl = (tab.adultBlockedUrl ?? '').trim();
    final targetHost = (tab.adultBlockedHost ?? '').trim().isNotEmpty
        ? tab.adultBlockedHost!.trim()
        : hostOfUrl(targetUrl);
    if (targetUrl.isEmpty) return false;
    final ok = await DeviceAuthEngine.verify(
      title: 'Adult Content Restricted',
      subtitle: 'Verify with fingerprint, face, or PIN to open ${targetHost.isNotEmpty ? targetHost : 'this site'}',
    );
    if (!ok) {
      notify('Verification cancelled');
      return false;
    }
    if (targetHost.isNotEmpty) {
      AdultFilterEngine.instance.allowHostForSession(targetHost);
    }
    tab.adultBlockedUrl = null;
    tab.adultBlockedHost = null;
    tab.pageErrorMessage = null;
    _bumpTabs();
    notifyListeners();
    final nav = webControllers[tab.id];
    if (nav != null && !tab.isHome) {
      await nav.allowAdultUrl(targetUrl, openHere: true);
    } else {
      for (final c in webControllers.values) {
        unawaited(c.allowAdultUrl(targetUrl, openHere: false));
      }
      loadInTab(tab, targetUrl);
    }
    notify('Unlocked ${targetHost.isNotEmpty ? targetHost : 'site'} for this session');
    return true;
  }

  /// Disabling Adult Filter requires phone lock verification (matching Kotlin `BrowserState.kt`).
  Future<bool> setAdultFilterGuarded(bool next) async {
    if (adultFilter && !next) {
      final ok = await DeviceAuthEngine.verify(
        title: 'Disable Adult Filter',
        subtitle: 'Confirm your screen lock to turn off the adult content filter',
      );
      if (!ok) {
        notify('Verification cancelled');
        return false;
      }
    }
    adultFilter = next;
    if (next) {
      unawaited(AdultFilterEngine.instance.init());
    } else {
      AdultFilterEngine.instance.clearSessionUnlocks();
      for (final t in tabs) {
        t.adultBlockedUrl = null;
        t.adultBlockedHost = null;
      }
    }
    pushPrivacyFlagsToAllTabs();
    _bumpTabs();
    notifyListeners();
    return true;
  }

  bool isSameSiteHost(String a, String b) => CookieGuard.sameSite(a, b);

  Future<void> _loadSavedSessions(SharedPreferences sp) async {
    final raw = await AurexBlobStore.readString('savedSessions_v1', legacyPrefs: sp);
    if (raw == null || raw.isEmpty) return;
    try {
      final list = await decodeJsonAsync(raw) as List;
      savedSessions.addAll(
        list.whereType<Map>().map((m) => SavedSession.fromJson(Map<String, dynamic>.from(m))),
      );
    } catch (_) {}
  }

  Future<void> _persistSavedSessions() async {
    await AurexBlobStore.writeString('savedSessions_v1', jsonEncode(savedSessions.map((s) => s.toJson()).toList()));
  }

  void saveCurrentSession(String name) {
    final normalWebTabs = tabs.where((t) => !t.incognito && !t.isHome).toList();
    if (normalWebTabs.isEmpty) {
      notify('Open at least one webpage to save a session');
      return;
    }
    final cleanName = name.trim().isEmpty ? 'Session ${savedSessions.length + 1}' : name.trim();
    savedSessions.insert(
      0,
      SavedSession(
        id: DateTime.now().millisecondsSinceEpoch,
        name: cleanName,
        savedAtMs: DateTime.now().millisecondsSinceEpoch,
        tabs: normalWebTabs.map((t) => SavedSessionTab(url: t.url, title: t.displayTitle)).toList(),
      ),
    );
    if (savedSessions.length > 20) savedSessions.removeLast();
    unawaited(_persistSavedSessions());
    notify('Saved "$cleanName" (${normalWebTabs.length} tabs)');
    _bumpTabs();
    notifyListeners();
  }

  void restoreSavedSession(SavedSession session) {
    if (session.tabs.isEmpty) return;
    for (var i = 0; i < session.tabs.length; i++) {
      final st = session.tabs[i];
      openNewTab(url: st.url, incognito: false, select: i == 0);
    }
    notify('Restored ${session.tabs.length} tabs from "${session.name}"');
  }

  void deleteSavedSession(int id) {
    savedSessions.removeWhere((s) => s.id == id);
    unawaited(_persistSavedSessions());
    _bumpTabs();
    notifyListeners();
  }

  void deleteTabGroup(int groupId) {
    tabGroups.removeWhere((g) => g.id == groupId);
    for (final t in tabs) {
      if (t.groupId == groupId) t.groupId = null;
    }
    unawaited(_persistSession());
    notify('Group deleted');
    _bumpTabs();
    notifyListeners();
  }

  void bulkCloseTabs(Set<int> tabIds) {
    if (tabIds.isEmpty) return;
    final indices = <int>[];
    for (var i = 0; i < tabs.length; i++) {
      if (tabIds.contains(tabs[i].id) && !tabs[i].pinned) indices.add(i);
    }
    for (final idx in indices.reversed) {
      closeTab(idx, silent: true);
    }
    if (indices.isNotEmpty) {
      notify('Closed ${indices.length} tab${indices.length == 1 ? '' : 's'}');
    }
  }

  void bulkAssignGroup(Set<int> tabIds, int? groupId) {
    for (final t in tabs) {
      if (tabIds.contains(t.id) && !t.incognito) t.groupId = groupId;
    }
    unawaited(_persistSession());
    _bumpTabs();
    notifyListeners();
  }

  void bulkTogglePin(Set<int> tabIds) {
    for (final t in tabs) {
      if (tabIds.contains(t.id)) t.pinned = !t.pinned;
    }
    unawaited(_persistSession());
    _bumpTabs();
    notifyListeners();
  }

  // ── Split Screen ──────────────────────────────────────────────────────────
  void openSplitScreen({BrowserTab? secondary}) {
    if (splitActive) {
      closeSplitScreen();
      return;
    }
    final primary = activeTab;
    BrowserTab? sec = secondary;
    if (sec == null || sec.id == primary.id) {
      sec = tabs.cast<BrowserTab?>().firstWhere(
            (t) => t != null && t.id != primary.id && t.incognito == primary.incognito,
            orElse: () => null,
          );
    }
    sec ??= openNewTab(incognito: primary.incognito, select: false);
    sec.isSleeping = false;
    sec.lastUsedMs = DateTime.now().millisecondsSinceEpoch;
    splitTabId = sec.id;
    webControllers[primary.id]?.setPaused(false);
    webControllers[sec.id]?.setPaused(false);
    splitFocusSecondary = false;
    splitRatio = 0.5;
    barVisible = true;
    notify('Split screen active');
    _bumpTabs();
    notifyListeners();
  }

  void closeSplitScreen() {
    if (splitTabId < 0) return;
    splitTabId = -1;
    splitFocusSecondary = false;
    webControllers[activeTab.id]?.setPaused(false);
    notify('Split screen closed');
    _bumpTabs();
    notifyListeners();
  }

  void swapSplitPanes() {
    if (!splitActive) return;
    final secIdx = tabs.indexWhere((t) => t.id == splitTabId);
    if (secIdx < 0) return;
    final oldPrimaryId = activeTab.id;
    currentIndex = secIdx;
    splitTabId = oldPrimaryId;
    splitFocusSecondary = !splitFocusSecondary;
    _bumpTabs();
    notifyListeners();
  }

  void focusSplitPane(bool secondary) {
    if (!splitActive || splitFocusSecondary == secondary) return;
    splitFocusSecondary = secondary;
    _bumpTabs();
    notifyListeners();
  }

  void setSplitRatio(double next) {
    splitRatio = next.clamp(0.28, 0.72);
    notifyListeners();
  }

  // ── LRU Tab Hibernation (saves RAM/battery with many open tabs) ──────────
  bool _isTabPlayingInBackground(BrowserTab t) =>
      t.id == inlinePip?.liveWebTabId ||
      t.id == webAudioPillTabId ||
      t.id == webAudioPlayerTabId ||
      (backgroundPlay && t.mediaState.playing);

  void _hibernateIdleTabsIfNeeded({int? maxLive}) {
    if (!tabHibernationEnabled) return;
    final cap = maxLive ??
        (AurexPerfTier.instance.low
            ? 1
            : ((AurexPerfTier.instance.balanced || AurexPerfTier.instance.lightGpu) ? 2 : 4));
    final liveCandidates = tabs
        .where((t) =>
            !t.isHome &&
            !t.isSleeping &&
            t.id != activeTab.id &&
            t.id != splitTabId &&
            !t.pinned &&
            !_isTabPlayingInBackground(t))
        .toList()
      ..sort((a, b) => a.lastUsedMs.compareTo(b.lastUsedMs));

    final activeLiveCount = tabs.where((t) => !t.isHome && !t.isSleeping).length;
    var toSleep = activeLiveCount - cap;
    for (final t in liveCandidates) {
      if (toSleep <= 0) break;
      t.isSleeping = true;
      webControllers.remove(t.id)?.dispose();
      toSleep--;
    }
    // Pause non-visible WebViews so background JS timers & surfaces don't burn GPU/CPU,
    // while keeping active floating PiP and background audio tabs running seamlessly.
    for (final t in tabs) {
      final visible = t.id == activeTab.id || t.id == splitTabId;
      webControllers[t.id]?.setPaused((!visible || _routeTransitionPaused) && !_isTabPlayingInBackground(t));
    }
  }

  /// Temporarily pauses the active non-media WebView during Flutter route transitions
  /// so Android Hybrid Composition SurfaceControl never stalls push/pop animations.
  void setRouteTransitionPaused(bool paused) {
    if (_routeTransitionPaused == paused) return;
    _routeTransitionPaused = paused;
    for (final t in tabs) {
      final visible = t.id == activeTab.id || t.id == splitTabId;
      if (!visible) continue;
      if (paused && _isTabPlayingInBackground(t)) continue;
      webControllers[t.id]?.setPaused(paused);
    }
  }

  /// Recreates a fresh PlatformView WebView when Android's Chromium renderer dies
  /// (`onRenderProcessGone`), because a dead WebView instance can never render again via reload().
  void recoverTabRenderer(BrowserTab tab, {bool crashed = true}) {
    if (crashed) {
      AppLog.recordRendererCrash();
    } else {
      AppLog.crumb('WebView', 'reload ${tab.incognito ? "<private>" : hostOfUrl(tab.url)}');
    }
    webControllers.remove(tab.id)?.dispose();
    tab.rendererKey = Object();
    tab.pageErrorMessage = null;
    tab.pageErrorCode = 0;
    tab.progress = 0.08;
    tab.isSleeping = false;
    notify(crashed ? 'Tab recovered from renderer crash' : 'Tab reloaded');
    _bumpTabs();
    notifyListeners();
  }

  // ── Reader Mode & TTS Read Aloud (Pure-Dart StudyToolsEngine parity) ──────
  Future<void> toggleReaderMode(BrowserTab tab) async {
    if (tab.isHome) {
      notify('Open an article first');
      return;
    }
    final wv = webControllers[tab.id];
    if (wv == null) return;
    final hex = '#${(accentColorValue & 0xFFFFFF).toRadixString(16).padLeft(6, '0')}';
    var res = (await wv.evaluateJs(ReaderEngine.buildScript(accentHex: hex))).trim();
    if (res.startsWith('"') && res.endsWith('"') && res.length >= 2) {
      res = res.substring(1, res.length - 1);
    }
    if (res.isEmpty || res == 'null') {
      res = await wv.readerMode();
    }
    if (res == 'exit') {
      tab.readerModeActive = false;
      notify('Reader mode closed');
    } else if (res.startsWith('ok:')) {
      tab.readerModeActive = true;
      notify('Reader mode · ~${res.substring(3)} min read');
    } else {
      tab.readerModeActive = false;
      notify('No article found on this page');
    }
  }

  Future<void> toggleReadAloud(BrowserTab tab) async {
    if (ttsState.active) {
      await NativeBridge.ttsStop();
      notify('Read aloud stopped');
      return;
    }
    if (tab.isHome) {
      notify('Open an article first');
      return;
    }
    final wv = webControllers[tab.id];
    if (wv == null) return;
    var text = '';
    try {
      final raw = await wv.evaluateJs(ReaderEngine.extractTextJs);
      if (raw.isNotEmpty && raw != 'null') {
        final decoded = await decodeJsonAsync(raw);
        if (decoded is String) text = decoded;
      }
    } catch (_) {}
    if (text.trim().length < 25) {
      text = await wv.extractArticleText();
    }
    if (text.trim().length < 25) {
      notify('No readable article text found');
      return;
    }
    await NativeBridge.ttsStart(tab.displayTitle, text);
    notify('Reading aloud…');
  }

  void cycleTtsSpeed() {
    const steps = [1.0, 1.25, 1.5, 2.0, 0.75];
    final idx = steps.indexWhere((s) => (s - ttsState.speed).abs() < 0.05);
    final next = steps[(idx + 1) % steps.length];
    NativeBridge.ttsSetSpeed(next);
  }

  // ── Bookmark Folders & Bulk Library Operations ────────────────────────────
  void moveBookmarkToFolder(String url, String folder) {
    final idx = bookmarks.indexWhere((b) => b.url == url);
    if (idx < 0) return;
    final old = bookmarks[idx];
    bookmarks[idx] = Bookmark(url: old.url, title: old.title, folder: folder, addedAtMs: old.addedAtMs);
    unawaited(_persistBookmarks());
    notify(folder.isEmpty ? 'Moved to Unfiled' : 'Moved to $folder');
    notifyListeners();
  }

  bool addCustomBookmark(
    String rawUrl,
    String rawTitle, {
    bool privateMode = false,
    String folder = '',
  }) {
    final norm = BookmarkValidator.normalizeUrl(rawUrl);
    if (norm == null) {
      notify('Enter a valid http/https URL');
      return false;
    }
    final list = privateMode ? privateBookmarks : bookmarks;
    final cleanTitle = rawTitle.trim().isEmpty ? hostOfUrl(norm) : rawTitle.trim();
    final cleanFolder = privateMode ? '' : folder.trim();
    if (cleanFolder.isNotEmpty && !bookmarkFolders.contains(cleanFolder)) {
      bookmarkFolders.add(cleanFolder);
    }
    list.removeWhere((b) => b.url == norm);
    list.insert(
      0,
      Bookmark(
        url: norm,
        title: cleanTitle,
        folder: cleanFolder,
        addedAtMs: DateTime.now().millisecondsSinceEpoch,
      ),
    );
    unawaited(_persistBookmarks());
    notify(privateMode ? 'Saved to Private bookmarks' : 'Bookmark added');
    notifyListeners();
    return true;
  }

  bool updateBookmark(
    String oldUrl, {
    required String rawTitle,
    required String rawUrl,
    bool privateMode = false,
    String? folder,
  }) {
    final norm = BookmarkValidator.normalizeUrl(rawUrl);
    if (norm == null) {
      notify('Enter a valid http/https URL');
      return false;
    }
    final list = privateMode ? privateBookmarks : bookmarks;
    final idx = list.indexWhere((b) => b.url == oldUrl);
    if (idx < 0) return false;
    final old = list[idx];
    final nextFolder = privateMode ? '' : (folder ?? old.folder).trim();
    if (nextFolder.isNotEmpty && !bookmarkFolders.contains(nextFolder)) {
      bookmarkFolders.add(nextFolder);
    }
    list[idx] = Bookmark(
      url: norm,
      title: rawTitle.trim().isEmpty ? hostOfUrl(norm) : rawTitle.trim(),
      folder: nextFolder,
      addedAtMs: old.addedAtMs,
    );
    unawaited(_persistBookmarks());
    notify('Bookmark updated');
    notifyListeners();
    return true;
  }

  void reorderBookmark(int fromIndex, int toIndex, {bool privateMode = false}) {
    final list = privateMode ? privateBookmarks : bookmarks;
    if (fromIndex < 0 || fromIndex >= list.length || toIndex < 0 || toIndex >= list.length || fromIndex == toIndex) {
      return;
    }
    final item = list.removeAt(fromIndex);
    list.insert(toIndex, item);
    unawaited(_persistBookmarks());
    notifyListeners();
  }

  void renameBookmarkFolder(String oldName, String newRawName) {
    final next = newRawName.trim();
    if (next.isEmpty || next == oldName || bookmarkFolders.contains(next)) return;
    final idx = bookmarkFolders.indexOf(oldName);
    if (idx < 0) return;
    bookmarkFolders[idx] = next;
    for (var i = 0; i < bookmarks.length; i++) {
      if (bookmarks[i].folder == oldName) {
        final b = bookmarks[i];
        bookmarks[i] = Bookmark(url: b.url, title: b.title, folder: next, addedAtMs: b.addedAtMs);
      }
    }
    unawaited(_persistBookmarks());
    notify('Folder renamed to $next');
    notifyListeners();
  }

  void deleteBookmarkFolder(String folder, {bool deleteBookmarks = false}) {
    bookmarkFolders.remove(folder);
    if (deleteBookmarks) {
      bookmarks.removeWhere((b) => b.folder == folder);
    } else {
      for (var i = 0; i < bookmarks.length; i++) {
        if (bookmarks[i].folder == folder) {
          final b = bookmarks[i];
          bookmarks[i] = Bookmark(url: b.url, title: b.title, folder: '', addedAtMs: b.addedAtMs);
        }
      }
    }
    unawaited(_persistBookmarks());
    notify('Folder deleted');
    notifyListeners();
  }

  int historyCountWithin(Duration window) {
    final cutoff = DateTime.now().millisecondsSinceEpoch - window.inMilliseconds;
    return history.where((h) => h.timeMs >= cutoff).length;
  }

  void clearHistoryWithin(Duration window, String label) {
    final cutoff = DateTime.now().millisecondsSinceEpoch - window.inMilliseconds;
    final before = history.length;
    history.removeWhere((h) => h.timeMs >= cutoff);
    final removed = before - history.length;
    if (removed > 0) {
      unawaited(_persistHistory(immediate: true));
      notify('Cleared $removed item${removed == 1 ? "" : "s"} ($label)');
      notifyListeners();
    } else {
      notify('No history in $label');
    }
  }

  void deleteHistoryForHost(String host) {
    final clean = host.trim().toLowerCase().replaceFirst('www.', '');
    if (clean.isEmpty) return;
    final before = history.length;
    history.removeWhere((h) => hostOfUrl(h.url).replaceFirst('www.', '').toLowerCase() == clean);
    final removed = before - history.length;
    if (removed > 0) {
      unawaited(_persistHistory(immediate: true));
      notify('Removed $removed visit${removed == 1 ? "" : "s"} to $clean');
      notifyListeners();
    }
  }

  void bookmarkHistoryUrls(Set<String> urls) {
    var added = 0;
    final existing = bookmarks.map((b) => b.url).toSet();
    final now = DateTime.now().millisecondsSinceEpoch;
    for (final h in history) {
      if (urls.contains(h.url) && existing.add(h.url)) {
        bookmarks.insert(0, Bookmark(url: h.url, title: h.title.isNotEmpty ? h.title : hostOfUrl(h.url), addedAtMs: now));
        added++;
      }
    }
    if (added > 0) {
      unawaited(_persistBookmarks());
      notify('Bookmarked $added page${added == 1 ? "" : "s"}');
      notifyListeners();
    } else {
      notify('Already bookmarked');
    }
  }

  void removeBookmarksBulk(Set<String> urls, {bool privateOnly = false}) {
    final target = privateOnly ? privateBookmarks : bookmarks;
    target.removeWhere((b) => urls.contains(b.url));
    unawaited(_persistBookmarks());
    notify('${urls.length} bookmark${urls.length == 1 ? "" : "s"} removed');
    notifyListeners();
  }

  void removeHistoryBulk(Set<String> urls) {
    history.removeWhere((h) => urls.contains(h.url));
    unawaited(_persistHistory());
    notify('${urls.length} history item${urls.length == 1 ? "" : "s"} removed');
    notifyListeners();
  }



  // ── Shared state fields accessed by part extensions ────────────────────────
  final Map<int, bool> _autoplayGuardState = <int, bool>{};
  final Map<int, int> _sbHealLastMs = {};
  int _lastOnlineWatchSaveMs = 0;
  int _lastOnlineAudioSaveMs = 0;
  int _lastLocalAudioSaveMs = 0;
  final Map<String, Future<ExtractedPageMedia>> _inFlightExtractions = {};
  final Set<String> _audioRecoveryInFlight = {};
  final Map<String, int> _audioRecoveryAttemptMs = {};
  Timer? _pendingMediaDeleteTimer;
  final List<LocalMediaItem> _pendingLocalDeletes = [];
  final Map<String, LocalResumeEntry> _pendingLocalVideoResumes = {};
  final Map<String, LocalResumeEntry> _pendingLocalAudioResumes = {};
  final Set<String> _pendingLocalFavorites = {};
  final List<VaultMediaItem> _pendingVaultDeletes = [];
  bool _shotCancelled = false;
  bool _lastWindowSecure = false;

  @override
  void dispose() {
    _disposed = true;
    _notifyCoalescePending = false;
    unawaited(flushPendingMediaDeletes());
    _toastTimer?.cancel();
    _sbNoticeTimer?.cancel();
    _saveDebounce?.cancel();
    _sessionDebounce?.cancel();
    _historyDebounce?.cancel();
    downloads.removeListener(_onDownloadsChanged);
    downloads.dispose();
    cloud.dispose();
    sponsorBlockEngine.dispose();
    sitePrivacyStore.dispose();
    privacyStats.dispose();
    distractions.dispose();
    SearchSuggestionEngine.dispose();
    for (final c in webControllers.values) {
      c.dispose();
    }
    webControllers.clear();
    themeRevision.dispose();
    audioStateNotifier.dispose();
    fullscreenPhaseNotifier.dispose();
    unawaited(_windowMetricsController.close());
    ptrStateNotifier.dispose();
    toastNotifier.dispose();
    snackNotifier.dispose();
    blockedRevision.dispose();
    loadProgressNotifier.dispose();
    _pipEnteringWatchdog?.cancel();
    barVisibleNotifier.dispose();
    toolbarRevision.dispose();
    tabPreviewRevision.dispose();
    _tabSnapshots.clear();
    mediaRevision.dispose();
    centralMedia.dispose();
    settingsRevision.dispose();
    tabsRevision.dispose();
    findMatchNotifier.dispose();
    super.dispose();
  }
}
