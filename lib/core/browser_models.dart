import 'engines/dark_engine.dart';
class SearchEngine {
  final String name;
  final String searchUrl;
  final bool isCustom;
  const SearchEngine(this.name, this.searchUrl, {this.isCustom = false});

  String buildSearchUrl(String query) {
    final enc = Uri.encodeQueryComponent(query);
    if (searchUrl.contains('%s')) return searchUrl.replaceAll('%s', enc);
    return '$searchUrl$enc';
  }

  Map<String, dynamic> toJson() => {'name': name, 'url': searchUrl};
  static SearchEngine fromJson(Map<String, dynamic> m) => SearchEngine(
        (m['name'] as String?) ?? 'Custom',
        (m['url'] as String?) ?? '',
        isCustom: true,
      );
}

class CustomFilterList {
  final String id;
  final String name;
  final String url;
  bool enabled;
  int ruleCount;
  int updatedAtMs;

  CustomFilterList({
    required this.id,
    required this.name,
    required this.url,
    this.enabled = true,
    this.ruleCount = 0,
    this.updatedAtMs = 0,
  });

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'url': url,
        'enabled': enabled,
        'ruleCount': ruleCount,
        'updatedAtMs': updatedAtMs,
      };

  static CustomFilterList fromJson(Map<String, dynamic> m) => CustomFilterList(
        id: (m['id'] as String?) ?? '',
        name: (m['name'] as String?) ?? 'Filter List',
        url: (m['url'] as String?) ?? '',
        enabled: (m['enabled'] as bool?) ?? true,
        ruleCount: (m['ruleCount'] as num?)?.toInt() ?? 0,
        updatedAtMs: (m['updatedAtMs'] as num?)?.toInt() ?? 0,
      );
}

class NativeFilterListItem {
  final String id;
  final String name;
  final String category;
  final String source;
  bool enabled;
  final int cachedBytes;
  final int updatedAtMs;

  NativeFilterListItem({
    required this.id,
    required this.name,
    required this.category,
    required this.source,
    required this.enabled,
    this.cachedBytes = 0,
    this.updatedAtMs = 0,
  });

  static NativeFilterListItem fromMap(Map<dynamic, dynamic> m) =>
      NativeFilterListItem(
        id: (m['id'] as String?) ?? '',
        name: (m['name'] as String?) ?? 'Filter List',
        category: (m['category'] as String?) ?? 'Ads',
        source: (m['source'] as String?) ?? '',
        enabled: (m['enabled'] as bool?) ?? true,
        cachedBytes: (m['cachedBytes'] as num?)?.toInt() ?? 0,
        updatedAtMs: (m['updatedAtMs'] as num?)?.toInt() ?? 0,
      );
}

const List<SearchEngine> kSearchEngines = [
  SearchEngine('Google', 'https://www.google.com/search?q='),
  SearchEngine('DuckDuckGo', 'https://duckduckgo.com/?q='),
  SearchEngine('Brave', 'https://search.brave.com/search?q='),
  SearchEngine('Bing', 'https://www.bing.com/search?q='),
  SearchEngine('Startpage', 'https://www.startpage.com/sp/search?query='),
  SearchEngine('Ecosia', 'https://www.ecosia.org/search?q='),
  SearchEngine('Yahoo', 'https://search.yahoo.com/search?p='),
];

enum MenuAction {
  newTab('newtab', 'New tab'),
  privateTab('private', 'Private tab'),
  history('history', 'History'),
  bookmark('bookmark', 'Bookmark'),
  mediaHub('media_hub', 'Aurex Player'),
  downloads('downloads', 'Downloads'),
  find('find', 'Find in page'),
  desktop('desktop', 'Desktop site'),
  darkSite('darksite', 'Dark mode'),
  distraction('distraction', 'Hide distracting items'),
  share('share', 'Share'),
  reader('reader', 'Reader mode'),
  tts('tts', 'Read aloud'),
  splitScreen('split', 'Split screen'),
  screenshot('screenshot', 'Long screenshot'),
  printPdf('print', 'Print / PDF'),
  addHome('add_home', 'Install as app'),
  extensions('extensions', 'Extensions'),
  settings('settings', 'Settings');

  final String id;
  final String label;
  const MenuAction(this.id, this.label);

  static MenuAction? byId(String id) {
    for (final a in values) {
      if (a.id == id) return a;
    }
    return null;
  }

  static const List<String> defaultPinned = [
    'media_hub', 'downloads', 'bookmark', 'history',
    'extensions',
    'tts', 'desktop', 'darksite', 'distraction', 'find', 'split', 'settings',
    'newtab', 'private', 'share', 'reader',
    'screenshot', 'print', 'add_home',
  ];
}

class DetectedStream {
  final String url;
  final String kind; // HLS, DASH, MP4, WEBM, AUDIO
  final int sizeBytes;
  final String referer;
  final String origin;
  final String ua;
  final String cookie;
  final String inlinePlaylist;
  final String audioUrl;

  const DetectedStream({
    required this.url,
    required this.kind,
    required this.sizeBytes,
    required this.referer,
    this.origin = '',
    required this.ua,
    this.cookie = '',
    this.inlinePlaylist = '',
    this.audioUrl = '',
  });
}

class MediaTrackOption {
  final String label;
  final String language;
  final String url;
  final String repId;
  final bool isDefault;

  const MediaTrackOption({
    required this.label,
    this.language = '',
    required this.url,
    this.repId = '',
    this.isDefault = false,
  });
}

class MediaQualityChoice {
  final String label;
  final String detail;
  final String url;
  final String audioUrl;
  final int height;
  final int estBytes;
  final bool isAudioOnly;
  final bool isHls;
  final bool isDash;
  final String dashVideoRepId;
  final String dashAudioRepId;
  final String referer;
  final String origin;
  final String ua;
  final String cookie;
  final String inlinePlaylist;
  final List<MediaTrackOption> audioTracks;
  final List<MediaTrackOption> subtitleTracks;

  const MediaQualityChoice({
    required this.label,
    required this.detail,
    required this.url,
    this.audioUrl = '',
    this.height = 0,
    this.estBytes = -1,
    this.isAudioOnly = false,
    this.isHls = false,
    this.isDash = false,
    this.dashVideoRepId = '',
    this.dashAudioRepId = '',
    this.referer = '',
    this.origin = '',
    this.ua = '',
    this.cookie = '',
    this.inlinePlaylist = '',
    this.audioTracks = const [],
    this.subtitleTracks = const [],
  });
}

const List<int> kTabGroupColors = [
  0xFF0A84FF, // Blue
  0xFFBF5AF2, // Purple
  0xFFFF375F, // Pink
  0xFFFF453A, // Red
  0xFFFF9F0A, // Orange
  0xFFFFD60A, // Yellow
  0xFF30D158, // Green
  0xFF64D2FF, // Teal
];

const List<String> kTabGroupIcons = [
  'folder', 'work', 'star', 'video', 'code', 'book', 'news', 'search',
];

class TabGroup {
  final int id;
  String name;
  int colorValue;
  String icon;

  TabGroup({
    required this.id,
    required this.name,
    required this.colorValue,
    this.icon = 'folder',
  });

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'color': colorValue,
        'icon': icon,
      };

  static TabGroup fromJson(Map<String, dynamic> m) => TabGroup(
        id: (m['id'] as num?)?.toInt() ?? 1,
        name: (m['name'] as String?) ?? 'Group',
        colorValue: (m['color'] as num?)?.toInt() ?? 0xFF0A84FF,
        icon: (m['icon'] as String?) ?? 'folder',
      );
}

class UaPresetOption {
  final String id;
  final String label;
  final String subtitle;
  const UaPresetOption(this.id, this.label, this.subtitle);
}

const List<UaPresetOption> kUaPresets = [
  UaPresetOption('auto', 'Auto', 'Modern Chrome (follows Desktop toggle)'),
  UaPresetOption('chrome_mobile', 'Chrome Mobile', 'Android Chrome (recommended)'),
  UaPresetOption('chrome_desktop', 'Chrome Desktop', 'Windows 11 Chrome'),
  UaPresetOption('safari_ios', 'Safari iOS', 'iPhone Safari 18'),
  UaPresetOption('firefox', 'Firefox', 'Android Firefox 136'),
  UaPresetOption('custom', 'Custom', 'Enter a custom User-Agent string'),
];

String uaPresetLabel(String id) {
  for (final p in kUaPresets) {
    if (p.id == id) return p.label;
  }
  return 'Auto';
}

class BrowserTab {
  final int id;
  final bool incognito;
  String url;
  String title;
  /// Optional user-defined tab label set via Rename tab (blank = use live page title).
  String customTitle;
  double progress;
  bool canGoBack;
  bool canGoForward;
  bool pinned;
  int? groupId;
  int blockedOnTab;
  int findCurrent;
  int findTotal;
  String? pageErrorMessage;
  bool readerModeActive = false;
  int pageErrorCode;
  String? adultBlockedUrl;
  String? adultBlockedHost;
  bool? privateDesktopOverride;
  String? privateUaPreset;
  String? privateCustomUa;
  bool? privateDarkOverride;
  DarkSiteRule? privateDarkRule;
  int lastUsedMs;
  bool isSleeping;
  Object rendererKey = Object();
  int openerId;
  String openerHost;
  bool hiddenPopup;
  int navGen;
  bool wipeHistoryOnBlank;
  int videoWidth;
  int videoHeight;
  final Set<String> autoRedirectUrls = {};
  final List<DetectedStream> detectedStreams = [];
  final List<DetectedStream> ytCapturedStreams = [];
  final List<String> subtitleUrls = [];
  final Set<String> skippedSbUuids = {};
  PageMediaState mediaState = PageMediaState.empty;
  int pipVideoState = 0;

  BrowserTab({
    required this.id,
    this.incognito = false,
    this.url = '',
    this.title = '',
    this.customTitle = '',
    this.progress = 1.0,
    this.canGoBack = false,
    this.canGoForward = false,
    this.pinned = false,
    this.groupId,
    this.blockedOnTab = 0,
    this.findCurrent = 0,
    this.findTotal = 0,
    this.pageErrorMessage,
    this.pageErrorCode = 0,
    int? lastUsedMs,
    this.isSleeping = false,
    this.openerId = -1,
    this.openerHost = '',
    this.hiddenPopup = false,
    this.navGen = 0,
    this.wipeHistoryOnBlank = false,
    this.videoWidth = 0,
    this.videoHeight = 0,
  }) : lastUsedMs = lastUsedMs ?? DateTime.now().millisecondsSinceEpoch;

  bool get isHome => url.trim().isEmpty;

  String get displayTitle {
    if (customTitle.trim().isNotEmpty) return customTitle.trim();
    if (isHome) return incognito ? 'Private tab' : 'New tab';
    if (title.trim().isNotEmpty) return title.trim();
    return hostOfUrl(url).isNotEmpty ? hostOfUrl(url) : url;
  }
}

class ClosedTab {
  final String url;
  final String title;
  final int closedAtMs;
  final int? groupId;

  const ClosedTab({
    required this.url,
    required this.title,
    required this.closedAtMs,
    this.groupId,
  });

  Map<String, dynamic> toJson() => {
        'url': url,
        'title': title,
        'closedAtMs': closedAtMs,
        if (groupId != null) 'groupId': groupId,
      };

  static ClosedTab fromJson(Map<String, dynamic> m) => ClosedTab(
        url: (m['url'] as String?) ?? '',
        title: (m['title'] as String?) ?? '',
        closedAtMs: (m['closedAtMs'] as num?)?.toInt() ?? 0,
        groupId: (m['groupId'] as num?)?.toInt(),
      );
}

class Bookmark {
  final String url;
  final String title;
  final String folder;
  final int addedAtMs;

  const Bookmark({
    required this.url,
    required this.title,
    this.folder = '',
    required this.addedAtMs,
  });

  Map<String, dynamic> toJson() => {
        'url': url,
        'title': title,
        'folder': folder,
        'addedAtMs': addedAtMs,
      };

  static Bookmark fromJson(Map<String, dynamic> m) => Bookmark(
        url: (m['url'] as String?) ?? '',
        title: (m['title'] as String?) ?? '',
        folder: (m['folder'] as String?) ?? '',
        addedAtMs: (m['addedAtMs'] as num?)?.toInt() ?? 0,
      );
}

int _historyEntryIdSeq = 1;

class HistoryEntry {
  final int id;
  final String url;
  final String title;
  final int timeMs;

  HistoryEntry({
    int? id,
    required this.url,
    required this.title,
    required this.timeMs,
  }) : id = id ?? (_historyEntryIdSeq++);

  Map<String, dynamic> toJson() => {'url': url, 'title': title, 'timeMs': timeMs};
  static HistoryEntry fromJson(Map<String, dynamic> m) => HistoryEntry(
        url: (m['url'] as String?) ?? '',
        title: (m['title'] as String?) ?? '',
        timeMs: (m['timeMs'] as num?)?.toInt() ?? 0,
      );
}

class TabMemStats {
  final int activeWebViews;
  final int sleepingTabs;
  final int totalTabs;
  final int appRamMb;

  const TabMemStats({
    required this.activeWebViews,
    required this.sleepingTabs,
    required this.totalTabs,
    required this.appRamMb,
  });
}

class InlineSkipEvent {
  final int id;
  final String label;
  final int backToMs;
  final bool showToast;
  final String category;

  const InlineSkipEvent({
    required this.id,
    required this.label,
    required this.backToMs,
    required this.showToast,
    this.category = 'sponsor',
  });
}

class SnackMessage {
  final int id;
  final String text;
  final String? actionLabel;
  final void Function()? onAction;

  const SnackMessage({
    required this.id,
    required this.text,
    this.actionLabel,
    this.onAction,
  });
}

enum DlStatus { queued, running, paused, queuedWifi, scheduled, merging, done, failed }

enum DlChunkState { queued, connecting, downloading, retrying, stalled, done }

class DlChunk {
  final int start;
  int end;
  int done;
  int flushedDone;
  bool active;
  int speedBps;
  DlChunkState state;
  int retryCount;
  DlChunk({
    required this.start,
    required this.end,
    this.done = 0,
    int? flushedDone,
    this.active = false,
    this.speedBps = 0,
    DlChunkState? state,
    this.retryCount = 0,
  })  : flushedDone = flushedDone ?? done,
        state = state ??
            ((end >= start && done >= (end - start) + 1)
                ? DlChunkState.done
                : (active ? DlChunkState.downloading : DlChunkState.queued));
  int get length => end >= start ? (end - start) + 1 : 0;
  int get currentOffset => start + done;
  int get flushedOffset => start + flushedDone;
  int get remaining => (length - done).clamp(0, length);
  bool get completed => length > 0 && done >= length;
  double get progress => length > 0 ? (done / length).clamp(0.0, 1.0) : 0.0;
  int get progressPercent => completed
      ? 100
      : (length > 0 ? ((done * 100) ~/ length).clamp(0, 99) : 0);
}

class DownloadItem {
  final int id;
  String url;
  String fileName;
  String filePath;
  String publicUri;
  String mime;
  final String qualityLabel;
  String userAgent;
  String referer;
  String origin;
  String sourcePageUrl;
  String cookie;
  String thumbnailUrl;
  final bool isHls;
  final bool isDash;
  final bool isAudioOnly;
  final String dashVideoRepId;
  final String dashAudioRepId;
  final String inlinePlaylist;
  String audioUrl;
  String? etag;
  bool urlExpired;
  int downloadedBytes;
  int totalBytes;
  int speedBytesPerSec;
  int etaSeconds;
  int partCount;
  int hlsDoneSegments;
  int hlsTotalSegments;
  int hlsVideoSegments;
  int activeWorkerCount;
  int scheduledAtMs;
  String? sha256;
  String? expectedSha256;
  String? error;
  String? statusNote;
  DlStatus status;
  List<DlChunk> chunks = [];
  List<DlChunk> audioChunks = [];
  List<int> segmentStates = [];

  DownloadItem({
    required this.id,
    required this.url,
    required this.fileName,
    required this.filePath,
    this.publicUri = '',
    required this.mime,
    this.qualityLabel = '',
    this.userAgent = '',
    this.referer = '',
    this.origin = '',
    this.sourcePageUrl = '',
    this.cookie = '',
    this.thumbnailUrl = '',
    this.isHls = false,
    this.isDash = false,
    this.isAudioOnly = false,
    this.dashVideoRepId = '',
    this.dashAudioRepId = '',
    this.inlinePlaylist = '',
    this.audioUrl = '',
    this.etag,
    this.urlExpired = false,
    this.downloadedBytes = 0,
    this.totalBytes = -1,
    this.speedBytesPerSec = 0,
    this.etaSeconds = -1,
    this.partCount = 1,
    this.hlsDoneSegments = 0,
    this.hlsTotalSegments = 0,
    this.hlsVideoSegments = 0,
    this.activeWorkerCount = 0,
    this.scheduledAtMs = 0,
    this.sha256,
    this.expectedSha256,
    this.status = DlStatus.running,
    this.error,
    this.statusNote,
  });

  double get progress {
    if ((isHls || isDash) && hlsTotalSegments > 0) {
      return (hlsDoneSegments / hlsTotalSegments).clamp(0.0, 1.0);
    }
    return totalBytes > 0 ? (downloadedBytes / totalBytes).clamp(0.0, 1.0) : 0.0;
  }

  int get progressPercent {
    if (status == DlStatus.done) return 100;
    if ((isHls || isDash) && hlsTotalSegments > 0) {
      if (hlsDoneSegments >= hlsTotalSegments) return 100;
      return ((hlsDoneSegments * 100) ~/ hlsTotalSegments).clamp(0, 99);
    }
    if (totalBytes > 0) {
      if (downloadedBytes >= totalBytes) return 100;
      return ((downloadedBytes * 100) ~/ totalBytes).clamp(0, 99);
    }
    return 0;
  }

  bool get hasParts =>
      chunks.length > 1 ||
      audioChunks.length > 1 ||
      (chunks.isNotEmpty && audioChunks.isNotEmpty) ||
      ((isHls || isDash) && hlsTotalSegments > 1);

  int get totalPartCount {
    if ((isHls || isDash) && hlsTotalSegments > 0) return hlsTotalSegments;
    return chunks.length + audioChunks.length;
  }

  int get donePartCount {
    if ((isHls || isDash) && hlsTotalSegments > 0) {
      return hlsDoneSegments.clamp(0, hlsTotalSegments);
    }
    var doneCnt = 0;
    for (final c in chunks) {
      if (c.completed) doneCnt++;
    }
    for (final c in audioChunks) {
      if (c.completed) doneCnt++;
    }
    return doneCnt;
  }

  bool? get sha256Verified {
    final a = sha256?.trim().toLowerCase();
    final e = expectedSha256?.trim().toLowerCase();
    if (a == null || a.isEmpty || e == null || e.isEmpty) return null;
    return a == e;
  }
}

String formatScheduleLabel(int scheduledAtMs) {
  if (scheduledAtMs <= 0) return 'Scheduled';
  final target = DateTime.fromMillisecondsSinceEpoch(scheduledAtMs);
  final diff = target.difference(DateTime.now());
  final hh = target.hour.toString().padLeft(2, '0');
  final mm = target.minute.toString().padLeft(2, '0');
  if (diff.isNegative || diff.inSeconds <= 15) return 'Starting soon ($hh:$mm)';
  if (diff.inMinutes < 60) return 'Scheduled · in ${diff.inMinutes}m ($hh:$mm)';
  final hrs = diff.inHours;
  final remM = diff.inMinutes % 60;
  return 'Scheduled · in ${hrs}h ${remM}m ($hh:$mm)';
}

String formatEta(int seconds) {
  if (seconds <= 0) return '';
  if (seconds < 60) return '${seconds}s left';
  final m = seconds ~/ 60;
  final s = seconds % 60;
  if (m < 60) return '${m}m ${s}s left';
  final h = m ~/ 60;
  return '${h}h ${m % 60}m left';
}

class UpdateInfo {
  final String version;
  final String notes;
  final String apkUrl;
  final int sizeBytes;
  final String sha256;
  final String pageUrl;
  final List<String> allVersions;
  final int behindCount;

  const UpdateInfo({
    required this.version,
    required this.notes,
    required this.apkUrl,
    this.sizeBytes = -1,
    this.sha256 = '',
    this.pageUrl = 'https://github.com/aman-nitb-cse/Aurex-Browser/releases',
    this.allVersions = const [],
    this.behindCount = 1,
  });

  bool get force => behindCount >= 2;

  Map<String, dynamic> toJson() => {'v': version, 'n': notes, 'u': apkUrl, 's': sizeBytes, 'h': sha256, 'p': pageUrl, 'a': allVersions};
}

final RegExp _kWwwPrefixRe = RegExp(r'^www\.');

String hostOfUrl(String raw) {
  final u = Uri.tryParse(raw.trim());
  return (u?.host ?? '').toLowerCase().replaceFirst(_kWwwPrefixRe, '');
}

String formatBytes(int bytes) {
  if (bytes <= 0) return '';
  if (bytes < 1024) return '$bytes B';
  if (bytes < 1024 * 1024) return '${(bytes / 1024).toStringAsFixed(1)} KB';
  if (bytes < 1024 * 1024 * 1024) return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MB';
  return '${(bytes / (1024 * 1024 * 1024)).toStringAsFixed(2)} GB';
}

String formatBytesOrZero(int bytes) => bytes <= 0 ? '0 B' : formatBytes(bytes);


const int kToolbarMaxItems = 6;
const List<String> kDefaultToolbarItems = ['newtab', 'tabs', 'download', 'menu'];

class ToolbarActionDef {
  final String id;
  final String label;
  const ToolbarActionDef(this.id, this.label);
}

const List<ToolbarActionDef> kAllToolbarActions = [
  ToolbarActionDef('menu', 'Menu (3-dot)'),
  ToolbarActionDef('newtab', 'New tab'),
  ToolbarActionDef('tabs', 'Tabs'),
  ToolbarActionDef('back', 'Back'),
  ToolbarActionDef('forward', 'Forward'),
  ToolbarActionDef('home', 'Home'),
  ToolbarActionDef('download', 'Downloads'),
  ToolbarActionDef('bookmark', 'Bookmark'),
  ToolbarActionDef('history', 'History'),
  ToolbarActionDef('private', 'Private tab'),
  ToolbarActionDef('close_tab', 'Close tab'),
  ToolbarActionDef('share', 'Share'),
  ToolbarActionDef('find', 'Find'),
  ToolbarActionDef('darksite', 'Dark mode'),
  ToolbarActionDef('desktop', 'Desktop'),
  ToolbarActionDef('reader', 'Reader'),
  ToolbarActionDef('tts', 'Read aloud'),
  ToolbarActionDef('split', 'Split screen'),
  ToolbarActionDef('media_hub', 'Media Hub'),
  ToolbarActionDef('screenshot', 'Long screenshot'),
];

class LinkContextData {
  final int tabId;
  final String url;
  final String imageUrl;
  final String title;
  const LinkContextData({
    required this.tabId,
    required this.url,
    required this.imageUrl,
    required this.title,
  });
}

class FrequentSite {
  final String host;
  final String title;
  final String url;
  final int visits;
  const FrequentSite({
    required this.host,
    required this.title,
    required this.url,
    required this.visits,
  });
}


class SslWarningData {
  final int tabId;
  final String host;
  final String url;
  final String reason;
  const SslWarningData({required this.tabId, required this.host, required this.url, required this.reason});
}

class JsDialogData {
  final int tabId;
  final String kind; // alert, confirm, prompt
  final String title;
  final String message;
  final String defaultValue;
  const JsDialogData({
    required this.tabId,
    required this.kind,
    required this.title,
    required this.message,
    required this.defaultValue,
  });
}

class SitePermRequestData {
  final int tabId;
  final String host;
  final List<String> kinds; // camera, microphone, location
  const SitePermRequestData({required this.tabId, required this.host, required this.kinds});
}


class SavedSessionTab {
  final String url;
  final String title;
  const SavedSessionTab({required this.url, required this.title});

  Map<String, dynamic> toJson() => {'url': url, 'title': title};
  static SavedSessionTab fromJson(Map<String, dynamic> m) => SavedSessionTab(
        url: (m['url'] as String?) ?? '',
        title: (m['title'] as String?) ?? '',
      );
}

class SavedSession {
  final int id;
  final String name;
  final int savedAtMs;
  final List<SavedSessionTab> tabs;

  const SavedSession({
    required this.id,
    required this.name,
    required this.savedAtMs,
    required this.tabs,
  });

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'savedAtMs': savedAtMs,
        'tabs': tabs.map((t) => t.toJson()).toList(),
      };

  static SavedSession fromJson(Map<String, dynamic> m) => SavedSession(
        id: (m['id'] as num?)?.toInt() ?? 0,
        name: (m['name'] as String?) ?? 'Session',
        savedAtMs: (m['savedAtMs'] as num?)?.toInt() ?? 0,
        tabs: ((m['tabs'] as List?) ?? const [])
            .whereType<Map>()
            .map((e) => SavedSessionTab.fromJson(Map<String, dynamic>.from(e)))
            .where((t) => t.url.isNotEmpty)
            .toList(),
      );
}

class TtsState {
  final bool active;
  final bool playing;
  final int index;
  final int total;
  final double speed;
  final String title;

  const TtsState({
    this.active = false,
    this.playing = false,
    this.index = 0,
    this.total = 0,
    this.speed = 1.0,
    this.title = '',
  });

  static const idle = TtsState();
}


class PageMediaState {
  final bool playing;
  final bool hasVideo;
  final double currentTimeSec;
  final double durationSec;
  final double rate;
  final String title;
  final String artist;
  final String artworkUrl;
  final bool userInitiated;

  const PageMediaState({
    this.playing = false,
    this.hasVideo = false,
    this.currentTimeSec = 0.0,
    this.durationSec = 0.0,
    this.rate = 1.0,
    this.title = '',
    this.artist = '',
    this.artworkUrl = '',
    this.userInitiated = false,
  });

  bool get hasActiveMedia => playing || durationSec >= 5.0;

  PageMediaState copyWith({
    bool? playing,
    bool? hasVideo,
    double? currentTimeSec,
    double? durationSec,
    double? rate,
    String? title,
    String? artist,
    String? artworkUrl,
    bool? userInitiated,
  }) =>
      PageMediaState(
        playing: playing ?? this.playing,
        hasVideo: hasVideo ?? this.hasVideo,
        currentTimeSec: currentTimeSec ?? this.currentTimeSec,
        durationSec: durationSec ?? this.durationSec,
        rate: rate ?? this.rate,
        title: title ?? this.title,
        artist: artist ?? this.artist,
        artworkUrl: artworkUrl ?? this.artworkUrl,
        userInitiated: userInitiated ?? this.userInitiated,
      );

  static const empty = PageMediaState();
}

String formatDurationSec(double sec) {
  final s = sec.isFinite && sec > 0 ? sec.floor() : 0;
  final h = s ~/ 3600;
  final m = (s % 3600) ~/ 60;
  final r = s % 60;
  final rs = r.toString().padLeft(2, '0');
  if (h > 0) return '$h:${m.toString().padLeft(2, '0')}:$rs';
  return '$m:$rs';
}


class LocalMediaItem {
  final String uri;
  final String filePath;
  final String title;
  final String fileName;
  final String folder;
  final String artist;
  final String mime;
  final int durationMs;
  final int sizeBytes;
  final int width;
  final int height;
  final int dateSec;
  final bool isVideo;

  const LocalMediaItem({
    required this.uri,
    this.filePath = '',
    required this.title,
    required this.fileName,
    required this.folder,
    required this.artist,
    required this.mime,
    required this.durationMs,
    required this.sizeBytes,
    required this.width,
    required this.height,
    required this.dateSec,
    required this.isVideo,
  });

  String get resTag {
    if (!isVideo || (width <= 0 && height <= 0)) return '';
    final shortSide = width < height ? width : height;
    if (shortSide >= 2160) return '4K';
    if (shortSide >= 1440) return '2K';
    if (shortSide >= 1080) return '1080p';
    if (shortSide >= 720) return '720p';
    if (shortSide >= 480) return '480p';
    if (shortSide >= 360) return '360p';
    return '';
  }

  static LocalMediaItem fromMap(Map<dynamic, dynamic> m) => LocalMediaItem(
        uri: (m['uri'] as String?) ?? '',
        filePath: (m['filePath'] as String?) ?? '',
        title: (m['title'] as String?) ?? 'Media',
        fileName: (m['fileName'] as String?) ?? '',
        folder: (m['folder'] as String?) ?? 'Media',
        artist: (m['artist'] as String?) ?? '',
        mime: (m['mime'] as String?) ?? 'video/mp4',
        durationMs: (m['durationMs'] as num?)?.toInt() ?? 0,
        sizeBytes: (m['sizeBytes'] as num?)?.toInt() ?? 0,
        width: (m['width'] as num?)?.toInt() ?? 0,
        height: (m['height'] as num?)?.toInt() ?? 0,
        dateSec: (m['dateSec'] as num?)?.toInt() ?? 0,
        isVideo: (m['isVideo'] as bool?) ?? true,
      );
}

class LocalResumeEntry {
  final int posMs;
  final int durMs;
  final int ts;
  const LocalResumeEntry({required this.posMs, required this.durMs, required this.ts});

  double get progress => durMs > 0 ? (posMs / durMs).clamp(0.0, 1.0) : 0.0;
}

class OnlineWatchItem {
  final String pageUrl;
  final String title;
  final double positionSec;
  final double durationSec;
  final int updatedAtMs;
  final String thumbnailUrl;
  final String streamUrl;
  final String audioUrl;
  final String ua;
  final String referer;
  final String origin;
  final String cookie;
  final bool isHls;
  final bool isDash;
  final String qualityTag;
  final int streamSavedAtMs;

  const OnlineWatchItem({
    required this.pageUrl,
    required this.title,
    required this.positionSec,
    required this.durationSec,
    required this.updatedAtMs,
    this.thumbnailUrl = '',
    this.streamUrl = '',
    this.audioUrl = '',
    this.ua = '',
    this.referer = '',
    this.origin = '',
    this.cookie = '',
    this.isHls = false,
    this.isDash = false,
    this.qualityTag = '',
    this.streamSavedAtMs = 0,
  });

  double get progress => durationSec > 0 ? (positionSec / durationSec).clamp(0.0, 1.0) : 0.0;

  bool get hasStreamSnapshot =>
      streamUrl.startsWith('http://') || streamUrl.startsWith('https://');

  bool isStreamSnapshotFresh({int? maxAgeMs}) {
    if (!hasStreamSnapshot) return false;
    final nowMs = DateTime.now().millisecondsSinceEpoch;
    final low = streamUrl.toLowerCase();
    final isYtGv = low.contains('googlevideo.com');
    // Check explicit URL expiry timestamp (e.g. YouTube/CDN ?expire=<unix_sec>)
    final uri = Uri.tryParse(streamUrl);
    var hasSignedToken = false;
    if (uri != null) {
      final qp = uri.queryParameters;
      final expRaw = qp['expire'] ?? qp['exp'] ?? qp['e'] ?? qp['expires'];
      if (expRaw != null && expRaw.isNotEmpty) {
        final expSec = int.tryParse(expRaw);
        if (expSec != null && expSec > 1600000000 && expSec < 4000000000) {
          final nowSec = nowMs ~/ 1000;
          if (expSec <= nowSec + 60) return false;
        }
      }
      hasSignedToken = qp.containsKey('token') ||
          qp.containsKey('sig') ||
          qp.containsKey('signature') ||
          qp.containsKey('hdnts') ||
          qp.containsKey('Policy') ||
          qp.containsKey('X-Amz-Signature') ||
          qp.containsKey('hash') ||
          qp.containsKey('auth');
    }
    if (streamSavedAtMs <= 0) return false;
    final age = nowMs - streamSavedAtMs;
    // Tighten default TTLs so stale signed CDN URLs trigger fast fresh extraction instead of stalling in ExoPlayer.
    final defaultLimit = isYtGv
        ? (3 * 60 + 30) * 60 * 1000
        : (hasSignedToken ? 2 * 60 * 60 * 1000 : 12 * 60 * 60 * 1000);
    final limit = maxAgeMs ?? defaultLimit;
    return age >= 0 && age <= limit;
  }

  OnlineWatchItem copyWith({
    String? pageUrl,
    String? title,
    double? positionSec,
    double? durationSec,
    int? updatedAtMs,
    String? thumbnailUrl,
    String? streamUrl,
    String? audioUrl,
    String? ua,
    String? referer,
    String? origin,
    String? cookie,
    bool? isHls,
    bool? isDash,
    String? qualityTag,
    int? streamSavedAtMs,
  }) =>
      OnlineWatchItem(
        pageUrl: pageUrl ?? this.pageUrl,
        title: title ?? this.title,
        positionSec: positionSec ?? this.positionSec,
        durationSec: durationSec ?? this.durationSec,
        updatedAtMs: updatedAtMs ?? this.updatedAtMs,
        thumbnailUrl: thumbnailUrl ?? this.thumbnailUrl,
        streamUrl: streamUrl ?? this.streamUrl,
        audioUrl: audioUrl ?? this.audioUrl,
        ua: ua ?? this.ua,
        referer: referer ?? this.referer,
        origin: origin ?? this.origin,
        cookie: cookie ?? this.cookie,
        isHls: isHls ?? this.isHls,
        isDash: isDash ?? this.isDash,
        qualityTag: qualityTag ?? this.qualityTag,
        streamSavedAtMs: streamSavedAtMs ?? this.streamSavedAtMs,
      );

  Map<String, dynamic> toJson() => {
        'pageUrl': pageUrl,
        'title': title,
        'positionSec': positionSec,
        'durationSec': durationSec,
        'updatedAtMs': updatedAtMs,
        if (thumbnailUrl.isNotEmpty) 'thumbnailUrl': thumbnailUrl,
        if (streamUrl.isNotEmpty) 'streamUrl': streamUrl,
        if (audioUrl.isNotEmpty) 'audioUrl': audioUrl,
        if (ua.isNotEmpty) 'ua': ua,
        if (referer.isNotEmpty) 'referer': referer,
        if (origin.isNotEmpty) 'origin': origin,
        if (cookie.isNotEmpty) 'cookie': cookie,
        if (isHls) 'isHls': true,
        if (isDash) 'isDash': true,
        if (qualityTag.isNotEmpty) 'qualityTag': qualityTag,
        if (streamSavedAtMs > 0) 'streamSavedAtMs': streamSavedAtMs,
      };

  static OnlineWatchItem fromJson(Map<String, dynamic> m) => OnlineWatchItem(
        pageUrl: (m['pageUrl'] as String?) ?? '',
        title: (m['title'] as String?) ?? '',
        positionSec: (m['positionSec'] as num?)?.toDouble() ?? 0.0,
        durationSec: (m['durationSec'] as num?)?.toDouble() ?? 0.0,
        updatedAtMs: (m['updatedAtMs'] as num?)?.toInt() ?? 0,
        thumbnailUrl: (m['thumbnailUrl'] as String?) ?? '',
        streamUrl: (m['streamUrl'] as String?) ?? '',
        audioUrl: (m['audioUrl'] as String?) ?? '',
        ua: (m['ua'] as String?) ?? '',
        referer: (m['referer'] as String?) ?? '',
        origin: (m['origin'] as String?) ?? '',
        cookie: (m['cookie'] as String?) ?? '',
        isHls: (m['isHls'] as bool?) ?? false,
        isDash: (m['isDash'] as bool?) ?? false,
        qualityTag: (m['qualityTag'] as String?) ?? '',
        streamSavedAtMs: (m['streamSavedAtMs'] as num?)?.toInt() ?? 0,
      );
}

class VaultMediaItem {
  final String id;
  final String title;
  final String originalName;
  final String mime;
  final int sizeBytes;
  final int durationMs;
  final int hiddenAtMs;
  final String vaultPath;
  final bool isVideo;

  const VaultMediaItem({
    required this.id,
    required this.title,
    required this.originalName,
    required this.mime,
    required this.sizeBytes,
    required this.durationMs,
    required this.hiddenAtMs,
    required this.vaultPath,
    required this.isVideo,
  });

  static VaultMediaItem fromMap(Map<dynamic, dynamic> m) => VaultMediaItem(
        id: (m['id'] as String?) ?? '',
        title: (m['title'] as String?) ?? 'Hidden video',
        originalName: (m['originalName'] as String?) ?? '',
        mime: (m['mime'] as String?) ?? 'video/mp4',
        sizeBytes: (m['sizeBytes'] as num?)?.toInt() ?? 0,
        durationMs: (m['durationMs'] as num?)?.toInt() ?? 0,
        hiddenAtMs: (m['hiddenAtMs'] as num?)?.toInt() ?? 0,
        vaultPath: (m['vaultPath'] as String?) ?? '',
        isVideo: (m['isVideo'] as bool?) ?? true,
      );
}


class ShotResultData {
  final String path;
  final int width;
  final int height;
  final int pages;
  final List<String> stripPaths;
  final String? limitNote;
  const ShotResultData({
    required this.path,
    required this.width,
    required this.height,
    required this.pages,
    this.stripPaths = const [],
    this.limitNote,
  });
}


class AudioTrackItem {
  final String uri;
  final String title;
  final String artist;
  final String ua;
  final String referer;
  final String origin;
  final String cookie;
  final bool isHls;
  final bool isDash;
  final String thumbnailUrl;
  final String pageUrl;

  const AudioTrackItem({
    required this.uri,
    required this.title,
    this.artist = '',
    this.ua = '',
    this.referer = '',
    this.origin = '',
    this.cookie = '',
    this.isHls = false,
    this.isDash = false,
    this.thumbnailUrl = '',
    this.pageUrl = '',
  });

  Map<String, dynamic> toMap() => {
        'uri': uri,
        'title': title,
        'artist': artist,
        'ua': ua,
        'referer': referer,
        'origin': origin,
        'cookie': cookie,
        'isHls': isHls,
        'isDash': isDash,
        if (thumbnailUrl.isNotEmpty) 'thumbnailUrl': thumbnailUrl,
        if (pageUrl.isNotEmpty) 'pageUrl': pageUrl,
      };
}

class AudioPlayerState {
  final bool active;
  final bool playing;
  final bool buffering;
  final String title;
  final String artist;
  final String uri;
  final int index;
  final int positionMs;
  final int durationMs;
  final bool shuffle;
  final int repeatMode; // 0=Off, 1=One, 2=All
  final double speed;
  final int eqPreset; // 0=Flat, 1=Bass Boost, 2=Vocal, 3=Cinema
  final int sleepRemainingSec;
  final bool sleepEndOfTrack;
  final String errorMessage;
  final bool errorExpired;
  final String errorUri;
  final List<AudioTrackItem> queue;

  const AudioPlayerState({
    this.active = false,
    this.playing = false,
    this.buffering = false,
    this.title = '',
    this.artist = '',
    this.uri = '',
    this.index = 0,
    this.positionMs = 0,
    this.durationMs = 0,
    this.shuffle = false,
    this.repeatMode = 0,
    this.speed = 1.0,
    this.eqPreset = 0,
    this.sleepRemainingSec = 0,
    this.sleepEndOfTrack = false,
    this.errorMessage = '',
    this.errorExpired = false,
    this.errorUri = '',
    this.queue = const [],
  });

  static const idle = AudioPlayerState();

  bool get hasError => errorMessage.isNotEmpty;

  static AudioPlayerState fromMap(Map<String, dynamic> m) {
    final rawQ = (m['queue'] as List?) ?? const [];
    final q = rawQ
        .whereType<Map>()
        .map((e) => AudioTrackItem(
              uri: (e['uri'] as String?) ?? '',
              title: (e['title'] as String?) ?? 'Track',
              artist: (e['artist'] as String?) ?? '',
            ))
        .toList();
    return AudioPlayerState(
      active: (m['active'] as bool?) ?? false,
      playing: (m['playing'] as bool?) ?? false,
      buffering: (m['buffering'] as bool?) ?? false,
      title: (m['title'] as String?) ?? '',
      artist: (m['artist'] as String?) ?? '',
      uri: (m['uri'] as String?) ?? '',
      index: (m['index'] as num?)?.toInt() ?? 0,
      positionMs: (m['positionMs'] as num?)?.toInt() ?? 0,
      durationMs: (m['durationMs'] as num?)?.toInt() ?? 0,
      shuffle: (m['shuffle'] as bool?) ?? false,
      repeatMode: (m['repeatMode'] as num?)?.toInt() ?? 0,
      speed: (m['speed'] as num?)?.toDouble() ?? 1.0,
      eqPreset: (m['eqPreset'] as num?)?.toInt() ?? 0,
      sleepRemainingSec: (m['sleepRemainingSec'] as num?)?.toInt() ?? 0,
      sleepEndOfTrack: (m['sleepEndOfTrack'] as bool?) ?? false,
      errorMessage: (m['errorMessage'] as String?) ?? '',
      errorExpired: (m['errorExpired'] as bool?) ?? false,
      errorUri: (m['errorUri'] as String?) ?? '',
      queue: q,
    );
  }
}

class InlinePipData {
  final int id;
  final String url;
  final String audioUrl;
  final String pageUrl;
  final String title;
  final String ua;
  final String referer;
  final String origin;
  final String cookie;
  final String subtitleUrl;
  final int startPosMs;
  final bool isHls;
  final bool isDash;
  final int videoWidth;
  final int videoHeight;
  final int? liveWebTabId;
  final bool incognito;

  bool get isLiveWeb => liveWebTabId != null;

  const InlinePipData({
    required this.id,
    required this.url,
    this.audioUrl = '',
    this.pageUrl = '',
    required this.title,
    this.ua = '',
    this.referer = '',
    this.origin = '',
    this.cookie = '',
    this.subtitleUrl = '',
    this.startPosMs = 0,
    this.isHls = false,
    this.isDash = false,
    this.videoWidth = 0,
    this.videoHeight = 0,
    this.liveWebTabId,
    this.incognito = false,
  });
}




class MediaPlaylist {
  final String id;
  String name;
  final List<String> uris;
  final bool isVideo;
  final int createdAtMs;

  MediaPlaylist({
    required this.id,
    required this.name,
    required this.uris,
    required this.isVideo,
    required this.createdAtMs,
  });

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'uris': uris,
        'isVideo': isVideo,
        'createdAtMs': createdAtMs,
      };

  static MediaPlaylist fromJson(Map<String, dynamic> m) => MediaPlaylist(
        id: (m['id'] as String?) ?? '',
        name: (m['name'] as String?) ?? 'Playlist',
        uris: ((m['uris'] as List?) ?? const []).map((e) => e.toString()).where((u) => u.isNotEmpty).toList(),
        isVideo: (m['isVideo'] as bool?) ?? true,
        createdAtMs: (m['createdAtMs'] as num?)?.toInt() ?? 0,
      );
}


class VideoQueueEntry {
  final String url;
  final String fallbackPath;
  final String fileName;
  final String audioUrl;
  final String pageUrl;
  final String posterUrl;
  final String title;
  final String folder;
  final String qualityTag;
  final int durationMs;
  final String ua;
  final String referer;
  final String origin;
  final String cookie;
  final String subtitleUrl;
  final String resumeKey;
  final int startPosMs;
  final bool isLocal;
  final bool isHls;
  final bool isDash;
  final int videoWidth;
  final int videoHeight;
  final List<MediaQualityChoice> streamChoices;
  final List<MediaTrackOption> subtitleTracks;

  const VideoQueueEntry({
    required this.url,
    this.fallbackPath = '',
    this.fileName = '',
    this.audioUrl = '',
    this.pageUrl = '',
    this.posterUrl = '',
    required this.title,
    this.folder = '',
    this.qualityTag = '',
    this.durationMs = 0,
    this.ua = '',
    this.referer = '',
    this.origin = '',
    this.cookie = '',
    this.subtitleUrl = '',
    this.resumeKey = '',
    this.startPosMs = 0,
    this.isLocal = false,
    this.isHls = false,
    this.isDash = false,
    this.videoWidth = 0,
    this.videoHeight = 0,
    this.streamChoices = const [],
    this.subtitleTracks = const [],
  });
}

class VideoPlayerLaunchRequest {
  final List<VideoQueueEntry> queue;
  final int startIndex;
  final bool secure;
  final bool incognito;
  final bool bgPlay;

  const VideoPlayerLaunchRequest({
    required this.queue,
    this.startIndex = 0,
    this.secure = false,
    this.incognito = false,
    this.bgPlay = true,
  });

  VideoQueueEntry get current => queue[startIndex.clamp(0, queue.length - 1)];
}
