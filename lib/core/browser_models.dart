import 'dart:convert';

class AurexThemeModes {
  static const int auto = 0;
  static const int light = 1;
  static const int dark = 2;
}

enum BackupFrequency {
  live('Live Sync'),
  daily('Daily'),
  weekly('Weekly'),
  manual('Manual Only');

  final String label;
  const BackupFrequency(this.label);

  static BackupFrequency fromName(String? raw) {
    for (final v in BackupFrequency.values) {
      if (v.name == raw) return v;
    }
    return BackupFrequency.live;
  }
}

enum StartWallpaperPreset {
  daybreak('Daybreak'),
  midnight('Midnight'),
  aurora('Aurora'),
  sunset('Sunset'),
  ocean('Ocean'),
  custom('Custom Photo');

  final String label;
  const StartWallpaperPreset(this.label);

  static StartWallpaperPreset fromName(String? raw) {
    for (final v in StartWallpaperPreset.values) {
      if (v.name == raw) return v;
    }
    return StartWallpaperPreset.daybreak;
  }
}

enum SearchEngine {
  google('Google', 'https://www.google.com/search?q='),
  duckDuckGo('DuckDuckGo', 'https://duckduckgo.com/?q='),
  brave('Brave', 'https://search.brave.com/search?q='),
  bing('Bing', 'https://www.bing.com/search?q='),
  startpage('Startpage', 'https://www.startpage.com/sp/search?query=');

  final String label;
  final String queryPrefix;
  const SearchEngine(this.label, this.queryPrefix);

  static SearchEngine fromName(String? raw) {
    for (final e in SearchEngine.values) {
      if (e.name == raw) return e;
    }
    return SearchEngine.google;
  }
}

enum ToolbarAction {
  back('Back'),
  forward('Forward'),
  addressBar('Address Bar', locked: true),
  tabs('Tabs'),
  menu('Menu', locked: true),
  home('Home'),
  reload('Reload'),
  bookmarks('Bookmarks'),
  history('History'),
  downloads('Downloads'),
  newTab('New Tab'),
  privateMode('Private Mode'),
  darkWeb('Dark Web'),
  hideItems('Hide Items'),
  settings('Settings');

  final String label;
  final bool locked;
  const ToolbarAction(this.label, {this.locked = false});

  static ToolbarAction? fromName(String? raw) {
    for (final v in ToolbarAction.values) {
      if (v.name == raw) return v;
    }
    return null;
  }
}

class ToolbarItemConfig {
  final ToolbarAction action;
  final bool visible;

  const ToolbarItemConfig({
    required this.action,
    required this.visible,
  });

  ToolbarItemConfig copyWith({bool? visible}) => ToolbarItemConfig(
        action: action,
        visible: action.locked ? true : (visible ?? this.visible),
      );

  Map<String, dynamic> toJson() => {
        'action': action.name,
        'visible': action.locked ? true : visible,
      };

  static ToolbarItemConfig? fromJson(Map<String, dynamic> m) {
    final act = ToolbarAction.fromName(m['action'] as String?);
    if (act == null) return null;
    return ToolbarItemConfig(
      action: act,
      visible: act.locked ? true : ((m['visible'] as bool?) ?? false),
    );
  }

  static List<ToolbarItemConfig> defaults() => const [
        ToolbarItemConfig(action: ToolbarAction.back, visible: true),
        ToolbarItemConfig(action: ToolbarAction.forward, visible: true),
        ToolbarItemConfig(action: ToolbarAction.addressBar, visible: true),
        ToolbarItemConfig(action: ToolbarAction.tabs, visible: true),
        ToolbarItemConfig(action: ToolbarAction.menu, visible: true),
        ToolbarItemConfig(action: ToolbarAction.home, visible: false),
        ToolbarItemConfig(action: ToolbarAction.reload, visible: false),
        ToolbarItemConfig(action: ToolbarAction.bookmarks, visible: false),
        ToolbarItemConfig(action: ToolbarAction.history, visible: false),
        ToolbarItemConfig(action: ToolbarAction.downloads, visible: false),
        ToolbarItemConfig(action: ToolbarAction.newTab, visible: false),
        ToolbarItemConfig(action: ToolbarAction.privateMode, visible: false),
        ToolbarItemConfig(action: ToolbarAction.darkWeb, visible: false),
        ToolbarItemConfig(action: ToolbarAction.hideItems, visible: false),
        ToolbarItemConfig(action: ToolbarAction.settings, visible: false),
      ];

  static List<ToolbarItemConfig> normalize(List<ToolbarItemConfig> loaded) {
    final seen = <ToolbarAction>{};
    final out = <ToolbarItemConfig>[];
    for (final item in loaded) {
      if (seen.add(item.action)) {
        out.add(item.copyWith(visible: item.visible));
      }
    }
    for (final def in defaults()) {
      if (seen.add(def.action)) {
        out.add(def);
      }
    }
    return out;
  }
}

class FindResult {
  final int current;
  final int total;
  const FindResult({this.current = 0, this.total = 0});
}

class SniffedMedia {
  final String url;
  final String title;
  final String kind; // mp4 | hls | dash | audio
  final int detectedAtMs;

  const SniffedMedia({
    required this.url,
    required this.title,
    required this.kind,
    required this.detectedAtMs,
  });
}

class WatchHistoryItem {
  final String id;
  final String url;
  final String title;
  final String kind;
  final double positionSec;
  final double durationSec;
  final int updatedAtMs;

  const WatchHistoryItem({
    required this.id,
    required this.url,
    required this.title,
    this.kind = 'mp4',
    required this.positionSec,
    required this.durationSec,
    required this.updatedAtMs,
  });

  double get progress =>
      durationSec > 0 ? (positionSec / durationSec).clamp(0.0, 1.0) : 0.0;

  Map<String, dynamic> toJson() => {
        'id': id,
        'url': url,
        'title': title,
        'kind': kind,
        'positionSec': positionSec,
        'durationSec': durationSec,
        'updatedAtMs': updatedAtMs,
      };

  static WatchHistoryItem fromJson(Map<String, dynamic> m) => WatchHistoryItem(
        id: (m['id'] as String?) ?? '',
        url: (m['url'] as String?) ?? '',
        title: (m['title'] as String?) ?? 'Video',
        kind: (m['kind'] as String?) ?? 'mp4',
        positionSec: (m['positionSec'] as num?)?.toDouble() ?? 0.0,
        durationSec: (m['durationSec'] as num?)?.toDouble() ?? 0.0,
        updatedAtMs: (m['updatedAtMs'] as num?)?.toInt() ?? 0,
      );
}

class BrowserTab {
  final String id;
  final String url; // empty = Aurex Start Page
  final String title;
  final bool isPrivate;
  final bool desktopMode;
  final bool webAppMode;
  final bool elementZapperActive;
  final bool isLoading;
  final double progress;
  final bool canGoBack;
  final bool canGoForward;
  final int blockedCount;
  final List<SniffedMedia> media;
  final int createdAtMs;

  const BrowserTab({
    required this.id,
    this.url = '',
    this.title = 'Start Page',
    this.isPrivate = false,
    this.desktopMode = false,
    this.webAppMode = false,
    this.elementZapperActive = false,
    this.isLoading = false,
    this.progress = 0,
    this.canGoBack = false,
    this.canGoForward = false,
    this.blockedCount = 0,
    this.media = const [],
    required this.createdAtMs,
  });

  bool get isStartPage => url.trim().isEmpty;

  String get host {
    if (isStartPage) return '';
    final uri = Uri.tryParse(url);
    return (uri?.host ?? '').toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
  }

  BrowserTab copyWith({
    String? url,
    String? title,
    bool? isPrivate,
    bool? desktopMode,
    bool? webAppMode,
    bool? elementZapperActive,
    bool? isLoading,
    double? progress,
    bool? canGoBack,
    bool? canGoForward,
    int? blockedCount,
    List<SniffedMedia>? media,
  }) =>
      BrowserTab(
        id: id,
        url: url ?? this.url,
        title: title ?? this.title,
        isPrivate: isPrivate ?? this.isPrivate,
        desktopMode: desktopMode ?? this.desktopMode,
        webAppMode: webAppMode ?? this.webAppMode,
        elementZapperActive: elementZapperActive ?? this.elementZapperActive,
        isLoading: isLoading ?? this.isLoading,
        progress: progress ?? this.progress,
        canGoBack: canGoBack ?? this.canGoBack,
        canGoForward: canGoForward ?? this.canGoForward,
        blockedCount: blockedCount ?? this.blockedCount,
        media: media ?? this.media,
        createdAtMs: createdAtMs,
      );

  Map<String, dynamic> toPersistJson() => {
        'id': id,
        'url': url,
        'title': title,
        'desktopMode': desktopMode,
        'webAppMode': webAppMode,
        'createdAtMs': createdAtMs,
      };

  static BrowserTab fromPersistJson(Map<String, dynamic> m) => BrowserTab(
        id: (m['id'] as String?) ?? '',
        url: (m['url'] as String?) ?? '',
        title: (m['title'] as String?) ?? 'Start Page',
        desktopMode: (m['desktopMode'] as bool?) ?? false,
        webAppMode: (m['webAppMode'] as bool?) ?? false,
        createdAtMs: (m['createdAtMs'] as num?)?.toInt() ?? 0,
      );
}

class BookmarkItem {
  final String id;
  final String title;
  final String url;
  final String folder;
  final bool showOnStartPage;
  final int createdAtMs;

  const BookmarkItem({
    required this.id,
    required this.title,
    required this.url,
    this.folder = 'General',
    this.showOnStartPage = false,
    required this.createdAtMs,
  });

  String get host {
    final uri = Uri.tryParse(url);
    return (uri?.host ?? '').toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
  }

  BookmarkItem copyWith({
    String? title,
    String? url,
    String? folder,
    bool? showOnStartPage,
  }) =>
      BookmarkItem(
        id: id,
        title: title ?? this.title,
        url: url ?? this.url,
        folder: folder ?? this.folder,
        showOnStartPage: showOnStartPage ?? this.showOnStartPage,
        createdAtMs: createdAtMs,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'title': title,
        'url': url,
        'folder': folder,
        'showOnStartPage': showOnStartPage,
        'createdAtMs': createdAtMs,
      };

  static BookmarkItem fromJson(Map<String, dynamic> m) => BookmarkItem(
        id: (m['id'] as String?) ?? '',
        title: (m['title'] as String?) ?? 'Bookmark',
        url: (m['url'] as String?) ?? '',
        folder: (m['folder'] as String?) ?? 'General',
        showOnStartPage: (m['showOnStartPage'] as bool?) ?? false,
        createdAtMs: (m['createdAtMs'] as num?)?.toInt() ?? 0,
      );
}

class HistoryEntry {
  final String id;
  final String title;
  final String url;
  final int visitedAtMs;

  const HistoryEntry({
    required this.id,
    required this.title,
    required this.url,
    required this.visitedAtMs,
  });

  String get host {
    final uri = Uri.tryParse(url);
    return (uri?.host ?? '').toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
  }

  Map<String, dynamic> toJson() => {
        'id': id,
        'title': title,
        'url': url,
        'visitedAtMs': visitedAtMs,
      };

  static HistoryEntry fromJson(Map<String, dynamic> m) => HistoryEntry(
        id: (m['id'] as String?) ?? '',
        title: (m['title'] as String?) ?? '',
        url: (m['url'] as String?) ?? '',
        visitedAtMs: (m['visitedAtMs'] as num?)?.toInt() ?? 0,
      );
}

enum DownloadStatus { queued, downloading, paused, completed, failed, cancelled }

class DownloadTask {
  final String id;
  final String url;
  final String fileName;
  final String savePath;
  final int totalBytes;
  final int downloadedBytes;
  final double speedBytesPerSec;
  final int chunks; // <1 GB = 4, 1-5 GB = 16, >5 GB = 32
  final DownloadStatus status;
  final String? error;
  final int createdAtMs;

  const DownloadTask({
    required this.id,
    required this.url,
    required this.fileName,
    required this.savePath,
    this.totalBytes = -1,
    this.downloadedBytes = 0,
    this.speedBytesPerSec = 0,
    this.chunks = 4,
    this.status = DownloadStatus.queued,
    this.error,
    required this.createdAtMs,
  });

  double get progress =>
      totalBytes > 0 ? (downloadedBytes / totalBytes).clamp(0.0, 1.0) : 0.0;

  DownloadTask copyWith({
    String? fileName,
    String? savePath,
    int? totalBytes,
    int? downloadedBytes,
    double? speedBytesPerSec,
    int? chunks,
    DownloadStatus? status,
    String? error,
    bool clearError = false,
  }) =>
      DownloadTask(
        id: id,
        url: url,
        fileName: fileName ?? this.fileName,
        savePath: savePath ?? this.savePath,
        totalBytes: totalBytes ?? this.totalBytes,
        downloadedBytes: downloadedBytes ?? this.downloadedBytes,
        speedBytesPerSec: speedBytesPerSec ?? this.speedBytesPerSec,
        chunks: chunks ?? this.chunks,
        status: status ?? this.status,
        error: clearError ? null : (error ?? this.error),
        createdAtMs: createdAtMs,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'url': url,
        'fileName': fileName,
        'savePath': savePath,
        'totalBytes': totalBytes,
        'downloadedBytes': downloadedBytes,
        'chunks': chunks,
        'status': status.name,
        'createdAtMs': createdAtMs,
      };

  static DownloadTask fromJson(Map<String, dynamic> m) {
    final stName = (m['status'] as String?) ?? 'paused';
    var st = DownloadStatus.paused;
    for (final v in DownloadStatus.values) {
      if (v.name == stName) st = v;
    }
    if (st == DownloadStatus.downloading || st == DownloadStatus.queued) {
      st = DownloadStatus.paused;
    }
    return DownloadTask(
      id: (m['id'] as String?) ?? '',
      url: (m['url'] as String?) ?? '',
      fileName: (m['fileName'] as String?) ?? 'download.bin',
      savePath: (m['savePath'] as String?) ?? '',
      totalBytes: (m['totalBytes'] as num?)?.toInt() ?? -1,
      downloadedBytes: (m['downloadedBytes'] as num?)?.toInt() ?? 0,
      chunks: (m['chunks'] as num?)?.toInt() ?? 4,
      status: st,
      createdAtMs: (m['createdAtMs'] as num?)?.toInt() ?? 0,
    );
  }

  static int computeChunksForSize(int totalBytes) {
    const oneGb = 1024 * 1024 * 1024;
    const fiveGb = 5 * oneGb;
    if (totalBytes <= 0 || totalBytes < oneGb) return 4;
    if (totalBytes <= fiveGb) return 16;
    return 32;
  }

  static String formatBytes(int bytes) {
    if (bytes < 0) return '—';
    if (bytes < 1024) return '$bytes B';
    if (bytes < 1024 * 1024) return '${(bytes / 1024).toStringAsFixed(1)} KB';
    if (bytes < 1024 * 1024 * 1024) return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MB';
    return '${(bytes / (1024 * 1024 * 1024)).toStringAsFixed(2)} GB';
  }
}

String encodeJsonList<T>(List<T> items, Map<String, dynamic> Function(T) toJson) =>
    jsonEncode(items.map(toJson).toList(growable: false));
