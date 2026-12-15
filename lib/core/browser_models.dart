import 'dart:convert';

enum NightFilterPreset {
  off('Off', 0x00000000),
  subtle('Subtle', 0x16FF9F0A),
  warm('Warm', 0x28FF8A00),
  deep('Deep Night', 0x40D96B00);

  final String label;
  final int tintColorValue;
  const NightFilterPreset(this.label, this.tintColorValue);

  static NightFilterPreset fromName(String? raw) {
    for (final v in NightFilterPreset.values) {
      if (v.name == raw) return v;
    }
    return NightFilterPreset.off;
  }
}

enum PageColorFilter {
  none('Normal'),
  grayscale('Grayscale'),
  highContrast('High Contrast'),
  colorBlind('Color-Blind Safe');

  final String label;
  const PageColorFilter(this.label);

  static PageColorFilter fromName(String? raw) {
    for (final v in PageColorFilter.values) {
      if (v.name == raw) return v;
    }
    return PageColorFilter.none;
  }
}

class AurexAccentPreset {
  final String name;
  final int colorValue;
  const AurexAccentPreset(this.name, this.colorValue);

  static const List<AurexAccentPreset> presets = [
    AurexAccentPreset('Daybreak', 0xFF0A84FF),
    AurexAccentPreset('Indigo', 0xFF5E5CE6),
    AurexAccentPreset('Orchid', 0xFFAF52DE),
    AurexAccentPreset('Emerald', 0xFF30D158),
    AurexAccentPreset('Amber', 0xFFFF9F0A),
    AurexAccentPreset('Rose', 0xFFFF375F),
  ];
}

class TabGroupTag {
  final String name;
  final int colorValue;
  const TabGroupTag(this.name, this.colorValue);

  static const List<TabGroupTag> presets = [
    TabGroupTag('', 0xFF8E8E93),
    TabGroupTag('Dev', 0xFF30D158),
    TabGroupTag('Study', 0xFFAF52DE),
    TabGroupTag('Research', 0xFF0A84FF),
    TabGroupTag('Media', 0xFFFF375F),
    TabGroupTag('Work', 0xFFFF9F0A),
  ];

  static int colorFor(String tagName) {
    for (final t in presets) {
      if (t.name.toLowerCase() == tagName.trim().toLowerCase()) return t.colorValue;
    }
    return 0xFF32ADE6;
  }
}

class WatchedPage {
  final String id;
  final String url;
  final String title;
  final String lastHash;
  final List<String> lastLines;
  final int lastCheckedMs;
  final bool hasChanged;
  final String diffSummary;

  const WatchedPage({
    required this.id,
    required this.url,
    required this.title,
    this.lastHash = '',
    this.lastLines = const [],
    this.lastCheckedMs = 0,
    this.hasChanged = false,
    this.diffSummary = '',
  });

  String get host =>
      (Uri.tryParse(url)?.host ?? '').toLowerCase().replaceFirst(RegExp(r'^www\.'), '');

  WatchedPage copyWith({
    String? title,
    String? lastHash,
    List<String>? lastLines,
    int? lastCheckedMs,
    bool? hasChanged,
    String? diffSummary,
  }) =>
      WatchedPage(
        id: id,
        url: url,
        title: title ?? this.title,
        lastHash: lastHash ?? this.lastHash,
        lastLines: lastLines ?? this.lastLines,
        lastCheckedMs: lastCheckedMs ?? this.lastCheckedMs,
        hasChanged: hasChanged ?? this.hasChanged,
        diffSummary: diffSummary ?? this.diffSummary,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'url': url,
        'title': title,
        'lastHash': lastHash,
        'lastLines': lastLines.take(25).toList(growable: false),
        'lastCheckedMs': lastCheckedMs,
        'hasChanged': hasChanged,
        'diffSummary': diffSummary,
      };

  static WatchedPage fromJson(Map<String, dynamic> m) => WatchedPage(
        id: (m['id'] as String?) ?? '',
        url: (m['url'] as String?) ?? '',
        title: (m['title'] as String?) ?? 'Watched Page',
        lastHash: (m['lastHash'] as String?) ?? '',
        lastLines: ((m['lastLines'] as List?) ?? const []).whereType<String>().toList(growable: false),
        lastCheckedMs: (m['lastCheckedMs'] as num?)?.toInt() ?? 0,
        hasChanged: (m['hasChanged'] as bool?) ?? false,
        diffSummary: (m['diffSummary'] as String?) ?? '',
      );
}

class TextSnippet {
  final String id;
  final String label;
  final String shortcut;
  final String content;
  final bool isPrivate;
  final int createdAtMs;

  const TextSnippet({
    required this.id,
    required this.label,
    this.shortcut = '',
    required this.content,
    this.isPrivate = false,
    required this.createdAtMs,
  });

  TextSnippet copyWith({
    String? label,
    String? shortcut,
    String? content,
    bool? isPrivate,
  }) =>
      TextSnippet(
        id: id,
        label: label ?? this.label,
        shortcut: shortcut ?? this.shortcut,
        content: content ?? this.content,
        isPrivate: isPrivate ?? this.isPrivate,
        createdAtMs: createdAtMs,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'label': label,
        'shortcut': shortcut,
        'content': content,
        'isPrivate': isPrivate,
        'createdAtMs': createdAtMs,
      };

  static TextSnippet fromJson(Map<String, dynamic> m) => TextSnippet(
        id: (m['id'] as String?) ?? '',
        label: (m['label'] as String?) ?? 'Snippet',
        shortcut: (m['shortcut'] as String?) ?? '',
        content: (m['content'] as String?) ?? '',
        isPrivate: (m['isPrivate'] as bool?) ?? false,
        createdAtMs: (m['createdAtMs'] as num?)?.toInt() ?? 0,
      );
}

class PageHeading {
  final int id;
  final int level; // 1..4
  final String text;

  const PageHeading({
    required this.id,
    required this.level,
    required this.text,
  });
}

class PageSeoMetadata {
  final String title;
  final String description;
  final String canonical;
  final String ogTitle;
  final String ogDescription;
  final String ogImage;
  final String lang;
  final int wordCount;
  final int linkCount;
  final int imageCount;
  final List<PageHeading> headings;

  const PageSeoMetadata({
    this.title = '',
    this.description = '',
    this.canonical = '',
    this.ogTitle = '',
    this.ogDescription = '',
    this.ogImage = '',
    this.lang = '',
    this.wordCount = 0,
    this.linkCount = 0,
    this.imageCount = 0,
    this.headings = const [],
  });
}

class BlockedRequestLog {
  final String host;
  final String pageHost;
  final int timestampMs;

  const BlockedRequestLog({
    required this.host,
    required this.pageHost,
    required this.timestampMs,
  });
}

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

enum UserAgentProfile {
  auto('Auto', ''),
  androidMobile(
    'Android',
    'Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36',
  ),
  iosSafari(
    'iOS Safari',
    'Mozilla/5.0 (iPhone; CPU iPhone OS 18_2 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.2 Mobile/15E148 Safari/604.1',
  ),
  macosChrome(
    'macOS Desktop',
    'Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36',
  ),
  windowsChrome(
    'Windows Desktop',
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36',
  );

  final String label;
  final String userAgent;
  const UserAgentProfile(this.label, this.userAgent);

  static UserAgentProfile fromName(String? raw) {
    for (final v in UserAgentProfile.values) {
      if (v.name == raw) return v;
    }
    return UserAgentProfile.auto;
  }
}

class ReadingListItem {
  final String id;
  final String url;
  final String title;
  final String siteName;
  final String byline;
  final int readMinutes;
  final int wordCount;
  final List<ReaderBlock> blocks;
  final bool isRead;
  final int savedAtMs;

  const ReadingListItem({
    required this.id,
    required this.url,
    required this.title,
    this.siteName = '',
    this.byline = '',
    this.readMinutes = 1,
    this.wordCount = 0,
    required this.blocks,
    this.isRead = false,
    required this.savedAtMs,
  });

  ReaderArticle toArticle() => ReaderArticle(
        title: title,
        byline: byline,
        siteName: siteName,
        url: url,
        readMinutes: readMinutes,
        wordCount: wordCount,
        blocks: blocks,
      );

  ReadingListItem copyWith({bool? isRead}) => ReadingListItem(
        id: id,
        url: url,
        title: title,
        siteName: siteName,
        byline: byline,
        readMinutes: readMinutes,
        wordCount: wordCount,
        blocks: blocks,
        isRead: isRead ?? this.isRead,
        savedAtMs: savedAtMs,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'url': url,
        'title': title,
        'siteName': siteName,
        'byline': byline,
        'readMinutes': readMinutes,
        'wordCount': wordCount,
        'blocks': blocks.map((b) => {'type': b.type, 'text': b.text}).toList(growable: false),
        'isRead': isRead,
        'savedAtMs': savedAtMs,
      };

  static ReadingListItem fromJson(Map<String, dynamic> m) {
    final rawBlocks = (m['blocks'] as List?)?.whereType<Map>().toList() ?? const [];
    final blocks = rawBlocks
        .map((b) => ReaderBlock(type: (b['type'] as String?) ?? 'p', text: (b['text'] as String?) ?? ''))
        .where((b) => b.text.isNotEmpty)
        .toList(growable: false);
    return ReadingListItem(
      id: (m['id'] as String?) ?? '',
      url: (m['url'] as String?) ?? '',
      title: (m['title'] as String?) ?? 'Saved Article',
      siteName: (m['siteName'] as String?) ?? '',
      byline: (m['byline'] as String?) ?? '',
      readMinutes: (m['readMinutes'] as num?)?.toInt() ?? 1,
      wordCount: (m['wordCount'] as num?)?.toInt() ?? 0,
      blocks: blocks,
      isRead: (m['isRead'] as bool?) ?? false,
      savedAtMs: (m['savedAtMs'] as num?)?.toInt() ?? 0,
    );
  }
}

class AurexUserscript {
  final String id;
  final String name;
  final String matchPattern; // '*' or comma-separated hosts like 'youtube.com, github.com'
  final String code;
  final bool isCss;
  final bool enabled;
  final bool builtIn;

  const AurexUserscript({
    required this.id,
    required this.name,
    this.matchPattern = '*',
    required this.code,
    this.isCss = false,
    this.enabled = true,
    this.builtIn = false,
  });

  bool matchesHost(String host) {
    final pat = matchPattern.trim().toLowerCase();
    if (pat.isEmpty || pat == '*' || pat == 'all') return true;
    final h = host.trim().toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
    if (h.isEmpty) return false;
    for (final raw in pat.split(',')) {
      final token = raw.trim().replaceFirst(RegExp(r'^\*\.'), '');
      if (token.isEmpty) continue;
      if (h == token || h.endsWith('.$token')) return true;
    }
    return false;
  }

  AurexUserscript copyWith({
    String? name,
    String? matchPattern,
    String? code,
    bool? isCss,
    bool? enabled,
  }) =>
      AurexUserscript(
        id: id,
        name: name ?? this.name,
        matchPattern: matchPattern ?? this.matchPattern,
        code: code ?? this.code,
        isCss: isCss ?? this.isCss,
        enabled: enabled ?? this.enabled,
        builtIn: builtIn,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'matchPattern': matchPattern,
        'code': code,
        'isCss': isCss,
        'enabled': enabled,
        'builtIn': builtIn,
      };

  static AurexUserscript fromJson(Map<String, dynamic> m) => AurexUserscript(
        id: (m['id'] as String?) ?? '',
        name: (m['name'] as String?) ?? 'Script',
        matchPattern: (m['matchPattern'] as String?) ?? '*',
        code: (m['code'] as String?) ?? '',
        isCss: (m['isCss'] as bool?) ?? false,
        enabled: (m['enabled'] as bool?) ?? true,
        builtIn: (m['builtIn'] as bool?) ?? false,
      );

  static List<AurexUserscript> defaultPresets() => const [
        AurexUserscript(
          id: 'builtin_cookie_banner',
          name: 'Auto-Hide Cookie Banners',
          matchPattern: '*',
          isCss: true,
          enabled: true,
          builtIn: true,
          code:
              '[id*="cookie-banner"], [class*="cookie-banner"], [id*="cookie-consent"], [class*="cookie-consent"], #onetrust-banner-sdk, .fc-consent-root, .qc-cmp2-container { display: none !important; visibility: hidden !important; pointer-events: none !important; }',
        ),
        AurexUserscript(
          id: 'builtin_unlock_copy',
          name: 'Unlock Copy & Text Selection',
          matchPattern: '*',
          isCss: false,
          enabled: false,
          builtIn: true,
          code:
              '(function(){try{var s=document.createElement("style");s.textContent="*,body{user-select:text !important;-webkit-user-select:text !important;}";document.head.appendChild(s);["copy","cut","contextmenu","selectstart"].forEach(function(e){document.addEventListener(e,function(ev){ev.stopPropagation();},true);});}catch(_){}})();',
        ),
        AurexUserscript(
          id: 'builtin_github_wide',
          name: 'GitHub Full-Width Code View',
          matchPattern: 'github.com',
          isCss: true,
          enabled: false,
          builtIn: true,
          code: '.container-xl, .container-lg { max-width: 96vw !important; }',
        ),
      ];
}

class DiscoveredFeed {
  final String title;
  final String url;
  const DiscoveredFeed({required this.title, required this.url});
}

class FeedSubscription {
  final String id;
  final String title;
  final String feedUrl;
  final int addedAtMs;

  const FeedSubscription({
    required this.id,
    required this.title,
    required this.feedUrl,
    required this.addedAtMs,
  });

  String get host =>
      (Uri.tryParse(feedUrl)?.host ?? '').toLowerCase().replaceFirst(RegExp(r'^www\.'), '');

  Map<String, dynamic> toJson() => {
        'id': id,
        'title': title,
        'feedUrl': feedUrl,
        'addedAtMs': addedAtMs,
      };

  static FeedSubscription fromJson(Map<String, dynamic> m) => FeedSubscription(
        id: (m['id'] as String?) ?? '',
        title: (m['title'] as String?) ?? 'Feed',
        feedUrl: (m['feedUrl'] as String?) ?? '',
        addedAtMs: (m['addedAtMs'] as num?)?.toInt() ?? 0,
      );
}

class FeedArticle {
  final String feedUrl;
  final String feedTitle;
  final String title;
  final String url;
  final String summary;
  final String publishedLabel;

  const FeedArticle({
    required this.feedUrl,
    required this.feedTitle,
    required this.title,
    required this.url,
    this.summary = '',
    this.publishedLabel = '',
  });

  String get host =>
      (Uri.tryParse(url)?.host ?? '').toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
}

class WebHighlight {
  final String id;
  final String url;
  final String host;
  final String pageTitle;
  final String text;
  final String colorHex; // #FACC15 | #38BDF8 | #4ADE80 | #F472B6
  final int createdAtMs;

  const WebHighlight({
    required this.id,
    required this.url,
    required this.host,
    required this.pageTitle,
    required this.text,
    this.colorHex = '#FACC15',
    required this.createdAtMs,
  });

  Map<String, dynamic> toJson() => {
        'id': id,
        'url': url,
        'host': host,
        'pageTitle': pageTitle,
        'text': text,
        'colorHex': colorHex,
        'createdAtMs': createdAtMs,
      };

  static WebHighlight fromJson(Map<String, dynamic> m) => WebHighlight(
        id: (m['id'] as String?) ?? '',
        url: (m['url'] as String?) ?? '',
        host: (m['host'] as String?) ?? '',
        pageTitle: (m['pageTitle'] as String?) ?? '',
        text: (m['text'] as String?) ?? '',
        colorHex: (m['colorHex'] as String?) ?? '#FACC15',
        createdAtMs: (m['createdAtMs'] as num?)?.toInt() ?? 0,
      );
}

class SavedSessionTab {
  final String title;
  final String url;
  final bool isPinned;

  const SavedSessionTab({
    required this.title,
    required this.url,
    this.isPinned = false,
  });

  String get host {
    final uri = Uri.tryParse(url);
    return (uri?.host ?? '').toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
  }

  Map<String, dynamic> toJson() => {
        'title': title,
        'url': url,
        if (isPinned) 'isPinned': true,
      };

  static SavedSessionTab fromJson(Map<String, dynamic> m) => SavedSessionTab(
        title: (m['title'] as String?) ?? 'Tab',
        url: (m['url'] as String?) ?? '',
        isPinned: (m['isPinned'] as bool?) ?? false,
      );
}

class SavedSession {
  final String id;
  final String name;
  final String workspaceName;
  final List<SavedSessionTab> tabs;
  final int savedAtMs;

  const SavedSession({
    required this.id,
    required this.name,
    this.workspaceName = 'Personal',
    required this.tabs,
    required this.savedAtMs,
  });

  SavedSession copyWith({String? name}) => SavedSession(
        id: id,
        name: name ?? this.name,
        workspaceName: workspaceName,
        tabs: tabs,
        savedAtMs: savedAtMs,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'workspaceName': workspaceName,
        'tabs': tabs.map((t) => t.toJson()).toList(growable: false),
        'savedAtMs': savedAtMs,
      };

  static SavedSession fromJson(Map<String, dynamic> m) {
    final rawTabs = (m['tabs'] as List?)?.whereType<Map>().toList() ?? const [];
    return SavedSession(
      id: (m['id'] as String?) ?? '',
      name: (m['name'] as String?) ?? 'Saved Session',
      workspaceName: (m['workspaceName'] as String?) ?? 'Personal',
      tabs: rawTabs
          .map((t) => SavedSessionTab.fromJson(Map<String, dynamic>.from(t)))
          .where((t) => t.url.isNotEmpty)
          .toList(growable: false),
      savedAtMs: (m['savedAtMs'] as num?)?.toInt() ?? 0,
    );
  }
}

class CustomBang {
  final String id;
  final String trigger; // always starts with '!'
  final String label;
  final String urlTemplate; // contains '{q}' or appends query to end

  const CustomBang({
    required this.id,
    required this.trigger,
    required this.label,
    required this.urlTemplate,
  });

  String get host {
    final clean = urlTemplate.replaceAll('{q}', 'test');
    return (Uri.tryParse(clean)?.host ?? '').toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
  }

  String buildUrl(String query) {
    final q = query.trim();
    if (q.isEmpty) {
      final h = host;
      return h.isNotEmpty ? 'https://$h' : urlTemplate.replaceAll('{q}', '');
    }
    final enc = Uri.encodeQueryComponent(q);
    if (urlTemplate.contains('{q}')) {
      return urlTemplate.replaceAll('{q}', enc);
    }
    return '$urlTemplate$enc';
  }

  Map<String, dynamic> toJson() => {
        'id': id,
        'trigger': trigger,
        'label': label,
        'urlTemplate': urlTemplate,
      };

  static CustomBang fromJson(Map<String, dynamic> m) => CustomBang(
        id: (m['id'] as String?) ?? '',
        trigger: (m['trigger'] as String?) ?? '!custom',
        label: (m['label'] as String?) ?? 'Custom Search',
        urlTemplate: (m['urlTemplate'] as String?) ?? '',
      );
}

class GrabbedResource {
  final String kind; // image | video | file | link
  final String url;
  final String label;

  const GrabbedResource({
    required this.kind,
    required this.url,
    required this.label,
  });

  String get host =>
      (Uri.tryParse(url)?.host ?? '').toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
}

class TabHistoryStep {
  final int offset; // negative for back, 0 current, positive for forward
  final String title;
  final String url;

  const TabHistoryStep({
    required this.offset,
    required this.title,
    required this.url,
  });
}

class PageNote {
  final String id;
  final String url;
  final String host;
  final String title;
  final String content;
  final int createdAtMs;
  final int updatedAtMs;

  const PageNote({
    required this.id,
    this.url = '',
    this.host = '',
    required this.title,
    required this.content,
    required this.createdAtMs,
    required this.updatedAtMs,
  });

  PageNote copyWith({
    String? title,
    String? content,
    int? updatedAtMs,
  }) =>
      PageNote(
        id: id,
        url: url,
        host: host,
        title: title ?? this.title,
        content: content ?? this.content,
        createdAtMs: createdAtMs,
        updatedAtMs: updatedAtMs ?? this.updatedAtMs,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'url': url,
        'host': host,
        'title': title,
        'content': content,
        'createdAtMs': createdAtMs,
        'updatedAtMs': updatedAtMs,
      };

  static PageNote fromJson(Map<String, dynamic> m) => PageNote(
        id: (m['id'] as String?) ?? '',
        url: (m['url'] as String?) ?? '',
        host: (m['host'] as String?) ?? '',
        title: (m['title'] as String?) ?? 'Quick Note',
        content: (m['content'] as String?) ?? '',
        createdAtMs: (m['createdAtMs'] as num?)?.toInt() ?? 0,
        updatedAtMs: (m['updatedAtMs'] as num?)?.toInt() ?? 0,
      );
}

class BrowserWorkspace {
  final String id;
  final String name;
  final int colorValue;

  const BrowserWorkspace({
    required this.id,
    required this.name,
    required this.colorValue,
  });

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'colorValue': colorValue,
      };

  static BrowserWorkspace fromJson(Map<String, dynamic> m) => BrowserWorkspace(
        id: (m['id'] as String?) ?? 'personal',
        name: (m['name'] as String?) ?? 'Personal',
        colorValue: (m['colorValue'] as num?)?.toInt() ?? 0xFF0A84FF,
      );
}

class ClosedTabRecord {
  final String url;
  final String title;
  final String workspaceId;
  final int closedAtMs;

  const ClosedTabRecord({
    required this.url,
    required this.title,
    required this.workspaceId,
    required this.closedAtMs,
  });
}

class ConsoleLogEntry {
  final String level; // log | warn | error | eval
  final String message;
  final int timestampMs;

  const ConsoleLogEntry({
    required this.level,
    required this.message,
    required this.timestampMs,
  });
}

class SiteOverride {
  final String host;
  final bool? adBlockEnabled; // null => inherit global
  final bool? forceDarkEnabled; // null => inherit global

  const SiteOverride({
    required this.host,
    this.adBlockEnabled,
    this.forceDarkEnabled,
  });

  bool get isEmpty => adBlockEnabled == null && forceDarkEnabled == null;

  SiteOverride copyWith({
    bool? adBlockEnabled,
    bool clearAdBlock = false,
    bool? forceDarkEnabled,
    bool clearForceDark = false,
  }) =>
      SiteOverride(
        host: host,
        adBlockEnabled: clearAdBlock ? null : (adBlockEnabled ?? this.adBlockEnabled),
        forceDarkEnabled: clearForceDark ? null : (forceDarkEnabled ?? this.forceDarkEnabled),
      );

  Map<String, dynamic> toJson() => {
        'host': host,
        if (adBlockEnabled != null) 'adBlockEnabled': adBlockEnabled,
        if (forceDarkEnabled != null) 'forceDarkEnabled': forceDarkEnabled,
      };

  static SiteOverride fromJson(Map<String, dynamic> m) => SiteOverride(
        host: (m['host'] as String?) ?? '',
        adBlockEnabled: m['adBlockEnabled'] as bool?,
        forceDarkEnabled: m['forceDarkEnabled'] as bool?,
      );
}

class FindResult {
  final int current;
  final int total;
  const FindResult({this.current = 0, this.total = 0});
}

class ReaderBlock {
  final String type; // h2 | p | quote | code | li
  final String text;
  const ReaderBlock({required this.type, required this.text});
}

class ReaderArticle {
  final String title;
  final String byline;
  final String siteName;
  final String url;
  final int readMinutes;
  final int wordCount;
  final List<ReaderBlock> blocks;

  const ReaderArticle({
    required this.title,
    this.byline = '',
    this.siteName = '',
    this.url = '',
    this.readMinutes = 1,
    this.wordCount = 0,
    required this.blocks,
  });

  String toMarkdown() {
    final sb = StringBuffer()
      ..writeln('# $title')
      ..writeln();
    if (byline.isNotEmpty || siteName.isNotEmpty) {
      sb
        ..writeln('*${[if (byline.isNotEmpty) byline, if (siteName.isNotEmpty) siteName, '$readMinutes min read'].join(' · ')}*')
        ..writeln();
    }
    if (url.isNotEmpty) {
      sb
        ..writeln('Source: $url')
        ..writeln();
    }
    for (final b in blocks) {
      switch (b.type) {
        case 'h2':
          sb.writeln('## ${b.text}\n');
          break;
        case 'quote':
          sb.writeln('> ${b.text}\n');
          break;
        case 'code':
          sb.writeln('```\n${b.text}\n```\n');
          break;
        case 'li':
          sb.writeln('- ${b.text}');
          break;
        default:
          sb.writeln('${b.text}\n');
      }
    }
    return sb.toString();
  }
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
  final int watchedAtMs;

  const WatchHistoryItem({
    required this.id,
    required this.url,
    required this.title,
    this.kind = 'mp4',
    this.positionSec = 0,
    this.durationSec = 0,
    required this.watchedAtMs,
  });

  double get progress =>
      durationSec > 1 ? (positionSec / durationSec).clamp(0.0, 1.0) : 0.0;

  Map<String, dynamic> toJson() => {
        'id': id,
        'url': url,
        'title': title,
        'kind': kind,
        'positionSec': positionSec,
        'durationSec': durationSec,
        'watchedAtMs': watchedAtMs,
      };

  static WatchHistoryItem fromJson(Map<String, dynamic> m) => WatchHistoryItem(
        id: (m['id'] as String?) ?? '',
        url: (m['url'] as String?) ?? '',
        title: (m['title'] as String?) ?? 'Video',
        kind: (m['kind'] as String?) ?? 'mp4',
        positionSec: (m['positionSec'] as num?)?.toDouble() ?? 0,
        durationSec: (m['durationSec'] as num?)?.toDouble() ?? 0,
        watchedAtMs: (m['watchedAtMs'] as num?)?.toInt() ?? 0,
      );
}

class BrowserTab {
  final String id;
  final String workspaceId;
  final String url; // empty string => Aurex Start Page
  final String title;
  final bool isPrivate;
  final bool isPinned;
  final bool isLoading;
  final double progress;
  final bool canGoBack;
  final bool canGoForward;
  final int blockedCount;
  final bool desktopMode;
  final bool elementZapperActive;
  final bool webAppMode;
  final bool isMuted;
  final int zoomPercent;
  final UserAgentProfile userAgentProfile;
  final String translatedLang;
  final int autoScrollSpeed; // 0=off, 1=slow, 2=medium, 3=fast
  final bool bionicReading;
  final double videoSpeed;
  final bool videoLoop;
  final int autoRefreshSec; // 0=off, 10/30/60/300
  final PageColorFilter colorFilter;
  final String groupTag; // '' = ungrouped, or Dev / Study / Research / Media / Work
  final int audioGainPercent; // 100..300
  final double bassDb; // -12..12
  final double midDb; // -12..12
  final double trebleDb; // -12..12
  final bool layoutOutlineActive;
  final bool boxInspectorActive;
  final bool isSleeping;
  final int lastActiveAtMs;
  final List<SniffedMedia> media;
  final List<DiscoveredFeed> discoveredFeeds;
  final int createdAtMs;

  const BrowserTab({
    required this.id,
    this.workspaceId = 'personal',
    this.url = '',
    this.title = 'Start Page',
    this.isPrivate = false,
    this.isPinned = false,
    this.isLoading = false,
    this.progress = 0.0,
    this.canGoBack = false,
    this.canGoForward = false,
    this.blockedCount = 0,
    this.desktopMode = false,
    this.elementZapperActive = false,
    this.webAppMode = false,
    this.isMuted = false,
    this.zoomPercent = 100,
    this.userAgentProfile = UserAgentProfile.auto,
    this.translatedLang = '',
    this.autoScrollSpeed = 0,
    this.bionicReading = false,
    this.videoSpeed = 1.0,
    this.videoLoop = false,
    this.autoRefreshSec = 0,
    this.colorFilter = PageColorFilter.none,
    this.groupTag = '',
    this.audioGainPercent = 100,
    this.bassDb = 0.0,
    this.midDb = 0.0,
    this.trebleDb = 0.0,
    this.layoutOutlineActive = false,
    this.boxInspectorActive = false,
    this.isSleeping = false,
    this.lastActiveAtMs = 0,
    this.media = const [],
    this.discoveredFeeds = const [],
    required this.createdAtMs,
  });

  bool get isStartPage => url.trim().isEmpty;

  String get host {
    if (url.trim().isEmpty) return '';
    final uri = Uri.tryParse(url);
    return (uri?.host ?? '').toLowerCase().replaceFirst(RegExp(r'^www\.'), '');
  }

  bool get isSecure => url.toLowerCase().startsWith('https://');

  BrowserTab copyWith({
    String? workspaceId,
    String? url,
    String? title,
    bool? isPrivate,
    bool? isPinned,
    bool? isLoading,
    double? progress,
    bool? canGoBack,
    bool? canGoForward,
    int? blockedCount,
    bool? desktopMode,
    bool? elementZapperActive,
    bool? webAppMode,
    bool? isMuted,
    int? zoomPercent,
    UserAgentProfile? userAgentProfile,
    String? translatedLang,
    int? autoScrollSpeed,
    bool? bionicReading,
    double? videoSpeed,
    bool? videoLoop,
    int? autoRefreshSec,
    PageColorFilter? colorFilter,
    String? groupTag,
    int? audioGainPercent,
    double? bassDb,
    double? midDb,
    double? trebleDb,
    bool? layoutOutlineActive,
    bool? boxInspectorActive,
    bool? isSleeping,
    int? lastActiveAtMs,
    List<SniffedMedia>? media,
    List<DiscoveredFeed>? discoveredFeeds,
  }) {
    return BrowserTab(
      id: id,
      workspaceId: workspaceId ?? this.workspaceId,
      url: url ?? this.url,
      title: title ?? this.title,
      isPrivate: isPrivate ?? this.isPrivate,
      isPinned: isPinned ?? this.isPinned,
      isLoading: isLoading ?? this.isLoading,
      progress: progress ?? this.progress,
      canGoBack: canGoBack ?? this.canGoBack,
      canGoForward: canGoForward ?? this.canGoForward,
      blockedCount: blockedCount ?? this.blockedCount,
      desktopMode: desktopMode ?? this.desktopMode,
      elementZapperActive: elementZapperActive ?? this.elementZapperActive,
      webAppMode: webAppMode ?? this.webAppMode,
      isMuted: isMuted ?? this.isMuted,
      zoomPercent: zoomPercent ?? this.zoomPercent,
      userAgentProfile: userAgentProfile ?? this.userAgentProfile,
      translatedLang: translatedLang ?? this.translatedLang,
      autoScrollSpeed: autoScrollSpeed ?? this.autoScrollSpeed,
      bionicReading: bionicReading ?? this.bionicReading,
      videoSpeed: videoSpeed ?? this.videoSpeed,
      videoLoop: videoLoop ?? this.videoLoop,
      autoRefreshSec: autoRefreshSec ?? this.autoRefreshSec,
      colorFilter: colorFilter ?? this.colorFilter,
      groupTag: groupTag ?? this.groupTag,
      audioGainPercent: audioGainPercent ?? this.audioGainPercent,
      bassDb: bassDb ?? this.bassDb,
      midDb: midDb ?? this.midDb,
      trebleDb: trebleDb ?? this.trebleDb,
      layoutOutlineActive: layoutOutlineActive ?? this.layoutOutlineActive,
      boxInspectorActive: boxInspectorActive ?? this.boxInspectorActive,
      isSleeping: isSleeping ?? this.isSleeping,
      lastActiveAtMs: lastActiveAtMs ?? this.lastActiveAtMs,
      media: media ?? this.media,
      discoveredFeeds: discoveredFeeds ?? this.discoveredFeeds,
      createdAtMs: createdAtMs,
    );
  }

  Map<String, dynamic> toPersistJson() => {
        'id': id,
        'workspaceId': workspaceId,
        'url': url,
        'title': title,
        'isPinned': isPinned,
        'desktopMode': desktopMode,
        'webAppMode': webAppMode,
        'groupTag': groupTag,
        'createdAtMs': createdAtMs,
      };

  static BrowserTab fromPersistJson(Map<String, dynamic> m) => BrowserTab(
        id: (m['id'] as String?) ?? '',
        workspaceId: (m['workspaceId'] as String?) ?? 'personal',
        url: (m['url'] as String?) ?? '',
        title: (m['title'] as String?) ?? 'Start Page',
        isPinned: (m['isPinned'] as bool?) ?? false,
        desktopMode: (m['desktopMode'] as bool?) ?? false,
        webAppMode: (m['webAppMode'] as bool?) ?? false,
        groupTag: (m['groupTag'] as String?) ?? '',
        createdAtMs: (m['createdAtMs'] as num?)?.toInt() ?? DateTime.now().millisecondsSinceEpoch,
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
    this.showOnStartPage = true,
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
        title: (m['title'] as String?) ?? '',
        url: (m['url'] as String?) ?? '',
        folder: (m['folder'] as String?) ?? 'General',
        showOnStartPage: (m['showOnStartPage'] as bool?) ?? true,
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
  final int chunks;
  final double speedBytesPerSec;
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
    this.chunks = 1,
    this.speedBytesPerSec = 0,
    this.status = DownloadStatus.queued,
    this.error,
    required this.createdAtMs,
  });

  double get progress =>
      (totalBytes > 0) ? (downloadedBytes / totalBytes).clamp(0.0, 1.0) : 0.0;

  DownloadTask copyWith({
    String? fileName,
    String? savePath,
    int? totalBytes,
    int? downloadedBytes,
    int? chunks,
    double? speedBytesPerSec,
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
        chunks: chunks ?? this.chunks,
        speedBytesPerSec: speedBytesPerSec ?? this.speedBytesPerSec,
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
    final rawStatus = (m['status'] as String?) ?? 'completed';
    var st = DownloadStatus.completed;
    for (final v in DownloadStatus.values) {
      if (v.name == rawStatus) {
        st = v;
        break;
      }
    }
    if (st == DownloadStatus.downloading || st == DownloadStatus.queued) {
      st = DownloadStatus.paused;
    }
    return DownloadTask(
      id: (m['id'] as String?) ?? '',
      url: (m['url'] as String?) ?? '',
      fileName: (m['fileName'] as String?) ?? 'download',
      savePath: (m['savePath'] as String?) ?? '',
      totalBytes: (m['totalBytes'] as num?)?.toInt() ?? -1,
      downloadedBytes: (m['downloadedBytes'] as num?)?.toInt() ?? 0,
      chunks: (m['chunks'] as num?)?.toInt() ?? 1,
      status: st,
      createdAtMs: (m['createdAtMs'] as num?)?.toInt() ?? 0,
    );
  }

  static String formatBytes(int bytes) {
    if (bytes < 0) return 'Unknown';
    if (bytes < 1024) return '$bytes B';
    if (bytes < 1024 * 1024) return '${(bytes / 1024).toStringAsFixed(1)} KB';
    if (bytes < 1024 * 1024 * 1024) return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MB';
    return '${(bytes / (1024 * 1024 * 1024)).toStringAsFixed(2)} GB';
  }
}

String encodeJsonList<T>(List<T> items, Map<String, dynamic> Function(T) toJson) =>
    jsonEncode(items.map(toJson).toList(growable: false));
