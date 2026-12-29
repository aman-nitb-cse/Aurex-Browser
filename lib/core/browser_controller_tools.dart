part of 'browser_controller.dart';

/// Long Screenshot, Zoom, Lifecycle, Warmup, DoH/Filters/Search, Tab Tools & Distraction Control.
extension BrowserControllerTools on BrowserController {
  // ── Part 7: Scrolling Long Screenshot Control ────────────────────────────

  void startLongScreenshot(BrowserTab tab, {bool fullPage = true, int? maxPages, int? bgColor}) {
    if (tab.isHome) {
      notify('Open a webpage first');
      return;
    }
    _shotCancelled = false;
    shotCapturing = true;
    shotManualMode = false;
    shotPages = 0;
    shotCoverage = 0.0;
    shotMaxPages = fullPage ? (maxPages ?? 35).clamp(1, 50) : 1;
    completedShot = null;
    final effectiveBg = bgColor ?? (isDarkWebFor(tab) ? darkBgArgbForTab(tab) : 0xFFFFFFFF);
    notifyListeners();
    webControllers[tab.id]?.captureScreenshot(
      fullPage: fullPage,
      maxPages: shotMaxPages,
      bgColor: effectiveBg,
    );
  }

  void setLongScreenshotManual(BrowserTab tab, bool manual) {
    if (!shotCapturing) return;
    shotManualMode = manual;
    notifyListeners();
    webControllers[tab.id]?.setScreenshotMode(manual);
  }

  void onShotModeChanged(bool manual) {
    if (!shotCapturing || shotManualMode == manual) return;
    shotManualMode = manual;
    notifyListeners();
  }

  void stopLongScreenshot(BrowserTab tab) {
    if (!shotCapturing) return;
    webControllers[tab.id]?.stopScreenshot();
  }

  void cancelLongScreenshot(BrowserTab tab) {
    if (!shotCapturing) return;
    _shotCancelled = true;
    shotCapturing = false;
    shotManualMode = false;
    shotCoverage = 0.0;
    completedShot = null;
    webControllers[tab.id]?.cancelScreenshot();
    notify('Screenshot cancelled');
    notifyListeners();
  }

  void onShotProgress(int pages, int maxPages, [double coverage = 0.0]) {
    if (_shotCancelled) return;
    shotPages = pages;
    shotMaxPages = maxPages;
    if (coverage > 0) shotCoverage = coverage.clamp(0.0, 1.0);
    notifyListeners();
  }

  void onShotDone(Map<String, dynamic> res) {
    shotCapturing = false;
    shotManualMode = false;
    shotCoverage = 0.0;
    if (_shotCancelled) {
      _shotCancelled = false;
      notifyListeners();
      return;
    }
    if (res['ok'] == true && (res['path'] as String?)?.isNotEmpty == true) {
      final rawStrips = res['strips'];
      final strips = rawStrips is List
          ? rawStrips.map((e) => e.toString()).where((s) => s.isNotEmpty).toList()
          : const <String>[];
      final note = (res['limitNote'] as String?)?.trim();
      completedShot = ShotResultData(
        path: res['path'] as String,
        width: (res['width'] as num?)?.toInt() ?? 0,
        height: (res['height'] as num?)?.toInt() ?? 0,
        pages: (res['pages'] as num?)?.toInt() ?? 1,
        stripPaths: strips,
        limitNote: (note != null && note.isNotEmpty) ? note : null,
      );
    } else {
      notify((res['error'] as String?) ?? 'Screenshot failed');
    }
    notifyListeners();
  }

  void consumeCompletedShot() {
    completedShot = null;
  }


  // ── Part 9: Per-Site Zoom + Cross-Domain Site Profile Sync ───────────────
  int textZoomForTab(BrowserTab tab) {
    final h = hostOfUrl(tab.url);
    if (h.isNotEmpty && siteZoomMap.containsKey(h)) return siteZoomMap[h]!;
    return defaultTextZoom;
  }

  void adjustSiteZoom(BrowserTab tab, int delta) {
    final h = hostOfUrl(tab.url);
    final next = (textZoomForTab(tab) + delta).clamp(60, 200);
    if (h.isNotEmpty) {
      if (next == defaultTextZoom) {
        siteZoomMap.remove(h);
      } else {
        siteZoomMap[h] = next;
      }
    } else {
      defaultTextZoom = next;
    }
    webControllers[tab.id]?.setTextZoom(next);
    unawaited(saveSettings());
    notify('Zoom $next%');
    notifyListeners();
  }

  void resetSiteZoom(BrowserTab tab) {
    final h = hostOfUrl(tab.url);
    if (h.isNotEmpty) siteZoomMap.remove(h);
    webControllers[tab.id]?.setTextZoom(defaultTextZoom);
    unawaited(saveSettings());
    notify('Zoom reset to $defaultTextZoom%');
    notifyListeners();
  }

  /// Keeps per-site Desktop/Custom UA, Dark Mode, Adblock, Popups & Zoom synchronized when host changes in a tab.
  void syncSiteProfileForTab(BrowserTab tab) {
    final h = hostOfUrl(tab.url);
    if (h.isEmpty) return;
    final desk = isDesktopFor(tab);
    final uaPre = uaPresetFor(tab);
    final cUa = customUaFor(tab);
    final dark = isDarkWebFor(tab);
    final ab = isAdblockForHost(h);
    final pop = isPopupAllowedForHost(h);
    final zoom = textZoomForTab(tab);
    final cfg = darkConfigJsonForTab(tab);
    final bg = darkBgArgbForTab(tab);
    final sig = '$h|$desk|$uaPre|$cUa|$dark|$ab|$pop|$zoom|$cfg|$bg';
    if (_lastSiteProfileSig[tab.id] == sig) return;
    _lastSiteProfileSig[tab.id] = sig;
    webControllers[tab.id]?.syncSiteProfile(
      desktop: desk,
      uaPreset: uaPre,
      customUa: cUa,
      darkWeb: dark,
      adblock: ab,
      sitePopupAllowed: pop,
      textZoom: zoom,
      darkConfigJson: cfg,
      darkBgArgb: bg,
    );
  }


  // ── Part 11: Dynamic FLAG_SECURE, Private RAM-Only Cleanup & Lifecycle Hooks ──

  void syncWindowSecurity() {
    final needSecure = activeTab.incognito ||
        (splitActive && splitSecondaryTab?.incognito == true) ||
        vaultUnlocked;
    if (needSecure != _lastWindowSecure) {
      _lastWindowSecure = needSecure;
      unawaited(NativeBridge.setWindowSecure(needSecure));
    }
  }

  void _cleanupAfterLastPrivateTabClosed() {
    distractions.clearPrivate();
    unawaited(NativeBridge.clearPrivateWebViewData());
    if (lockPrivateTabs) {
      privateUnlocked = false;
    }
  }

  void switchToNormalTab() {
    final idx = tabs.indexWhere((t) => !t.incognito);
    if (idx >= 0) {
      selectTab(idx);
    } else {
      openNewTab(incognito: false, select: true);
    }
  }

  void onAppPaused() {
    unawaited(_persistSession(immediate: true));
    unawaited(_persistHistory(immediate: true));
    unawaited(_flushBlockedCountersNow());
    unawaited(privacyStats.persist());
    unawaited(saveSettings(immediate: true));
    if (!inPipMode && !inPipEntering) {
      for (final t in tabs) {
        if (t.mediaState.playing ||
            t.id == webAudioPillTabId ||
            t.id == webAudioPlayerTabId ||
            t.id == inlinePip?.liveWebTabId ||
            (backgroundPlay && t.mediaState.hasActiveMedia)) {
          continue;
        }
        webControllers[t.id]?.setPaused(true);
      }
      if (AurexPerfTier.instance.low) {
        PaintingBinding.instance.imageCache.clear();
      }
    }
    if (clearOnExitHistory || clearOnExitCookies || clearOnExitCache) {
      unawaited(AurexPrefs.get().then((sp) => sp.setBool('clearOnExitPending', true)));
    }
    if (lockPrivateTabs && privateUnlocked) {
      privateUnlocked = false;
    }
    if (vaultUnlocked) {
      lockVideoVault();
    }
    _bumpTabs();
    notifyListeners();
  }

  Future<void> onAppResumed() async {
    unawaited(AurexPerfTier.instance.refreshFromSystem());
    if (inPipEntering && !inPipMode) {
      _pipEnteringWatchdog?.cancel();
      _pipEnteringWatchdog = null;
      inPipEntering = false;
      _bumpTabs();
      notifyListeners();
    }
    if (!_routeTransitionPaused) {
      if (!activeTab.isHome) {
        unawaited(webControllers[activeTab.id]?.setActive());
      }
      webControllers[activeTab.id]?.setPaused(false);
      webControllers[splitTabId]?.setPaused(false);
    }
    if (!inPipMode && inlineWebPlayerTabId == null && inlinePip?.isLiveWeb != true) {
      final activeWv = webControllers[activeTab.id];
      if (activeWv != null) {
        unawaited(activeWv.pipCommand(
          'try{if(window.__lqPipOn&&window.__lqPip&&window.__lqPip.exit)window.__lqPip.exit();}catch(e){}',
        ));
      }
    }
    syncWindowSecurity();
    unawaited(AurexPrefs.get().then((sp) => sp.setBool('clearOnExitPending', false)));
    downloads.checkScheduledNow();
    unawaited(refreshDefaultBrowserStatus());
    unawaited(maybeRunScheduledBackup());
    if (wifiOnlyDownloads) {
      final onWifi = await NativeBridge.isOnWifi();
      if (onWifi && downloads.items.any((d) => d.status == DlStatus.queuedWifi)) {
        downloads.resumeAll();
      }
    }
  }


  // ── Part 12: Deferred Startup Warmup, Memory Trimming & Performance Telemetry ──

  int get liveWebViewCount => tabs.where((t) => !t.isHome && !t.isSleeping).length;
  int get sleepingTabCount => tabs.where((t) => !t.isHome && t.isSleeping).length;

  Future<void> _runDeferredWarmup(SharedPreferences sp) async {
    unawaited(extensions.load());
    final deferredPrefs = await Future.wait<Object?>([
      PlayerPrefsEngine.instance.load(sp),
      MediaVisibilityPrefs.load(),
      CobaltPrefs.load(sp),
      _loadHistory(sp),
      _loadOnlineWatchHistory(sp),
      _loadSavedSessions(sp),
    ]);
    mediaShowInGallery = deferredPrefs[1] as bool;
    downloads.showInGallery = mediaShowInGallery;
    unawaited(FaviconEngine.instance.prewarmHosts([
      ...bookmarks.map((b) => b.url),
      ...privateBookmarks.map((b) => b.url),
      ...history.take(24).map((h) => h.url),
      ...tabs.where((t) => !t.isHome).map((t) => t.url),
      ...onlineWatchHistory.take(12).map((o) => o.pageUrl),
      ...onlineAudioHistory.take(8).map((o) => o.pageUrl),
    ]));
    unawaited(prewarmContinueWatchingThumbnails());
    final rawFl = sp.getString('customFilterLists_v1');
    if (rawFl != null && rawFl.isNotEmpty) {
      try {
        for (final e in (await decodeJsonAsync(rawFl) as List).whereType<Map>()) {
          final fl = CustomFilterList.fromJson(Map<String, dynamic>.from(e));
          if (fl.url.startsWith('http')) customFilterLists.add(fl);
        }
      } catch (_) {}
    }
    unawaited(NativeBridge.configureDoh(dohProviderId, customDohUrl));
    coldStartMs = StartupTimer.firstFrameMs > 0
        ? StartupTimer.firstFrameMs
        : await NativeBridge.getStartupElapsedMs();
    await Future.wait([
      AurexPerfTier.instance.refreshFromSystem(),
      DeviceCaps.warmUp(),
      if (adultFilter) AdultFilterEngine.instance.init(),
      downloads.init(),
      sponsorBlockEngine.load(),
      SiteQualityPrefs.load(),
      maybeRunScheduledBackup(),
      lang.init(),
      cloud.readAccount().then((acc) => cloudAccount = acc),
      AppLog.readLastCrash().then((c) => lastCrashSummary = c),
      NativeBridge.isMediaLauncherEnabled().then((on) => mediaLauncherEnabled = on),
      NativeBridge.isDefaultBrowser().then((d) => isDefaultBrowser = d),
    ]);
    sponsorBlock = sponsorBlockEngine.enabled;
    themeRevision.value++;
    _bumpTabs();
    notifyListeners();

    // Defer low-priority maintenance & GitHub update check so startup CPU/network stay 100% free
    Future<void>.delayed(const Duration(seconds: 3), () {
      pruneInactiveTabs();
      unawaited(sitePrivacyStore.pruneUnusedPermissions(permAutoResetDays));
      unawaited(MemoryWatchdog.isTightMemory().then((tight) {
        if (tight) trimMemory(aggressive: false);
      }));
      unawaited(FaviconEngine.instance.cleanLegacyCaches());
      unawaited(AurexCacheManager.autoTrimIfNeeded());
      unawaited(_checkUpdatesQuietly());
      unawaited(loadFilterListsStatus());
      unawaited(_maybeAutoRefreshFilterLists());
    });
  }

  void trimMemory({bool aggressive = false}) {
    final limit = aggressive ? 1 : 2;
    _hibernateIdleTabsIfNeeded(maxLive: limit);
    SearchSuggestionEngine.trim(aggressive: aggressive);
    FaviconEngine.instance.trim(aggressive: aggressive);
    AurexImageCache.instance.trim(aggressive: aggressive);
    SocialMediaExtractor.trimCache(aggressive: aggressive);
    AurexHttp.trim();
    DnsEngine.instance.trimCache();
    PaintingBinding.instance.imageCache.clear();
    if (aggressive) {
      trimGlassCaches();
      clearAppleIconCache();
      PaintingBinding.instance.imageCache.clearLiveImages();
      unawaited(AurexCacheManager.cleanStaleTempDirs(aggressive: true));
    }
    notifyListeners();
  }


  // ── Part 14: DoH, Custom Filter Lists, Custom Search Engines & Bookmarks HTML ──

  Future<void> setDohConfig(int id, {String? customUrl}) async {
    dohProviderId = id.clamp(0, DnsEngine.providers.length - 1);
    if (customUrl != null) customDohUrl = customUrl.trim();
    DnsEngine.instance.configure(dohProviderId, customDohUrl);
    await NativeBridge.configureDoh(dohProviderId, customDohUrl);
    await saveSettings();
    notifyListeners();
  }

  Future<DohTestResult> testDohConnection() =>
      DnsEngine.instance.testEndpoint(testMode: dohProviderId, testCustom: customDohUrl);

  void addCustomSearchEngine(String name, String url) {
    final n = name.trim();
    final u = url.trim();
    if (n.isEmpty || (!u.startsWith('http://') && !u.startsWith('https://'))) {
      notify('Enter a valid name and https:// search URL');
      return;
    }
    customSearchEngines.add(SearchEngine(n, u, isCustom: true));
    searchEngineIndex = allSearchEngines.length - 1;
    unawaited(saveSettings());
    notify('Added search engine: $n');
    notifyListeners();
  }

  void removeCustomSearchEngine(int customIdx) {
    if (customIdx < 0 || customIdx >= customSearchEngines.length) return;
    final removed = customSearchEngines.removeAt(customIdx);
    if (searchEngineIndex >= allSearchEngines.length) searchEngineIndex = 0;
    unawaited(saveSettings());
    notify('Removed ${removed.name}');
    notifyListeners();
  }

  Future<void> addCustomFilterList(String name, String url) async {
    final u = url.trim();
    if (!u.startsWith('http://') && !u.startsWith('https://')) {
      notify('Enter a valid https:// filter list URL');
      return;
    }
    final fl = CustomFilterList(
      id: DateTime.now().millisecondsSinceEpoch.toString(),
      name: name.trim().isEmpty ? hostOfUrl(u) : name.trim(),
      url: u,
      enabled: true,
    );
    customFilterLists.insert(0, fl);
    await saveSettings();
    notifyListeners();
    await refreshCustomFilterLists();
  }

  Future<void> toggleCustomFilterList(CustomFilterList fl, bool enabled) async {
    fl.enabled = enabled;
    await saveSettings();
    notifyListeners();
    await refreshCustomFilterLists();
  }

  Future<void> removeCustomFilterList(CustomFilterList fl) async {
    customFilterLists.remove(fl);
    await saveSettings();
    notifyListeners();
    await refreshCustomFilterLists();
  }

  static ({List<String> domains, List<String> keywords, List<String> cosmetic, int count}) _parseFilterBody(String body) {
    final domains = <String>[]; final keywords = <String>[]; final cosmetic = <String>[];
    final wsRe = RegExp(r'\s+'); var count = 0;
    for (final raw in body.split('\n')) {
      final trimmed = raw.trim(); if (trimmed.isEmpty) continue;
      final l = trimmed.toLowerCase();
      if (l.startsWith('!') || l.startsWith('#') || l.codeUnitAt(0) == 91) continue;
      if (l.startsWith('||') && l.endsWith('^')) {
        final d = l.substring(2, l.length - 1); if (d.contains('.') && !d.contains('/')) { domains.add(d); count++; }
      } else if (l.startsWith('0.0.0.0 ') || l.startsWith('127.0.0.1 ')) {
        final parts = l.split(wsRe); if (parts.length >= 2 && parts[1].contains('.')) { domains.add(parts[1]); count++; }
      } else if (l.startsWith('##') && !l.contains('#@#') && l.length >= 4 && l.length <= 120) {
        final sel = trimmed.substring(2).trim(); if (sel.isNotEmpty && !sel.contains('{') && !sel.contains('}')) { cosmetic.add(sel); count++; }
      } else if (!l.contains('##') && !l.contains('@@') && l.length >= 6 && l.length <= 48 && !l.contains(' ')) {
        keywords.add(l.replaceAll('|', '').replaceAll('^', '').replaceAll('*', '')); count++;
      }
      if (count >= 4000) break;
    }
    return (domains: domains, keywords: keywords, cosmetic: cosmetic, count: count);
  }

  void _applyNativeFilterStatus(Map<String, dynamic> status) {
    if (status.isEmpty) return;
    nativeFilterRuleCount = (status['ruleCount'] as num?)?.toInt() ?? nativeFilterRuleCount;
    nativeFilterHostCount = (status['hostCount'] as num?)?.toInt() ?? nativeFilterHostCount;
    nativeFilterLastUpdateMs = (status['lastUpdateMs'] as num?)?.toInt() ?? nativeFilterLastUpdateMs;
    nativeFilterUpdateDays = ((status['updateDays'] as num?)?.toInt() ?? nativeFilterUpdateDays).clamp(1, 7);
    nativeFilterEngineType = (status['engineType'] as String?) ?? nativeFilterEngineType;
    final rawLists = status['builtinLists'];
    if (rawLists is List) {
      nativeFilterLists = rawLists
          .whereType<Map>()
          .map((m) => NativeFilterListItem.fromMap(m))
          .toList();
    }
  }

  Future<void> loadFilterListsStatus() async {
    final status = await NativeBridge.getFilterListsStatus();
    if (status.isEmpty) return;
    _applyNativeFilterStatus(status);
    notifyListeners();
  }

  Future<void> toggleBuiltinFilterList(String id, bool enabled) async {
    for (final item in nativeFilterLists) {
      if (item.id == id) {
        item.enabled = enabled;
        break;
      }
    }
    notifyListeners();
    final status = await NativeBridge.toggleBuiltinFilterList(id, enabled);
    _applyNativeFilterStatus(status);
    notifyListeners();
    Future<void>.delayed(const Duration(milliseconds: 1400), () {
      unawaited(loadFilterListsStatus());
    });
  }

  Future<void> setFilterUpdateInterval(int days) async {
    final d = days.clamp(1, 7);
    nativeFilterUpdateDays = d;
    notifyListeners();
    final status = await NativeBridge.setFilterUpdateInterval(d);
    _applyNativeFilterStatus(status);
    notifyListeners();
  }


  Future<void> _maybeAutoRefreshFilterLists() async {
    if (customFilterLists.isEmpty) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    final maxAgeMs = nativeFilterUpdateDays.clamp(1, 7) * 24 * 60 * 60 * 1000;
    final needsRefresh = customFilterLists.any(
      (fl) => fl.enabled && (fl.updatedAtMs == 0 || now - fl.updatedAtMs >= maxAgeMs),
    );
    if (!needsRefresh) return;
    await refreshCustomFilterLists(silent: true);
  }

  Future<void> refreshAllFilterLists({bool silent = false}) async {
    if (filterListsSyncing) return;
    filterListsSyncing = true;
    notifyListeners();
    try {
      final nativeFuture = NativeBridge.refreshNativeFilterLists(force: true);
      final customFuture = _syncCustomFilterListsInternal();
      final nativeStatus = await nativeFuture;
      final customTotal = await customFuture;
      _applyNativeFilterStatus(nativeStatus);
      if (!silent) {
        final total = nativeFilterRuleCount + customTotal;
        notify(total > 0
            ? 'Filter lists updated (${BrowserController.formatCompactCount(total)} rules)'
            : 'Filter lists are up to date');
      }
    } finally {
      filterListsSyncing = false;
      notifyListeners();
    }
  }

  Future<int> _syncCustomFilterListsInternal() async {
    final domains = <String>{}; final keywords = <String>{}; final cosmetic = <String>{};
    final sp = await AurexPrefs.get();
    final client = AurexHttp.shared;
    final enabledLists = customFilterLists.where((fl) => fl.enabled).toList();
    for (final fl in enabledLists) {
      String? body;
      try {
        final res = await client.get(Uri.parse(fl.url)).timeout(const Duration(seconds: 10));
        if (res.statusCode == 200 && res.body.isNotEmpty) {
          final fresh = res.body;
          body = fresh;
          await AurexBlobStore.writeString('fl_cache_${fl.id}', fresh.length > 400000 ? fresh.substring(0, 400000) : fresh);
          fl.updatedAtMs = DateTime.now().millisecondsSinceEpoch;
        }
      } catch (_) {}
      body ??= await AurexBlobStore.readString('fl_cache_${fl.id}', legacyPrefs: sp);
      if (body == null || body.isEmpty) continue;
      final text = body;
      final parsed = await Isolate.run(() => _parseFilterBody(text));
      domains.addAll(parsed.domains); keywords.addAll(parsed.keywords); cosmetic.addAll(parsed.cosmetic); fl.ruleCount = parsed.count;
    }
    await NativeBridge.setCustomFilterRules(domains.take(8000).toList(), keywords.take(400).toList(), cosmetic: cosmetic.take(160).toList());
    await saveSettings();
    return domains.length + keywords.length + cosmetic.length;
  }

  Future<void> refreshCustomFilterLists({bool silent = false}) async {
    if (filterListsSyncing) return;
    filterListsSyncing = true;
    notifyListeners();
    try {
      final total = await _syncCustomFilterListsInternal();
      if (!silent) {
        notify('Custom filter lists synced ($total rules)');
      }
    } finally {
      filterListsSyncing = false;
      notifyListeners();
    }
  }

  Future<void> exportBookmarksHtml() async {
    final html = BookmarkHtmlCodec.exportHtml(bookmarks);
    final bytes = Uint8List.fromList(utf8.encode(html));
    final res = await NativeBridge.exportLocalBackup(bytes, 'Aurex_Bookmarks.html');
    notify(res['ok'] == true ? 'Exported ${bookmarks.length} bookmarks (HTML)' : ((res['error'] as String?) ?? 'Export cancelled'));
  }

  Future<void> importBookmarksHtml() async {
    final pick = await NativeBridge.importLocalBackup();
    if (pick['ok'] != true || pick['bytes'] is! Uint8List) {
      notify((pick['error'] as String?) ?? 'Import cancelled');
      return;
    }
    final raw = utf8.decode(pick['bytes'] as Uint8List, allowMalformed: true);
    final parsed = BookmarkHtmlCodec.importHtml(raw);
    if (parsed.isEmpty) {
      notify('No bookmarks found in HTML file');
      return;
    }
    final existing = bookmarks.map((b) => b.url).toSet();
    var added = 0;
    for (final b in parsed) {
      if (b.folder.isNotEmpty && !bookmarkFolders.contains(b.folder)) {
        bookmarkFolders.add(b.folder);
      }
      if (existing.add(b.url)) {
        bookmarks.add(b);
        added++;
      }
    }
    await _persistBookmarks();
    notify('Imported $added new bookmark${added == 1 ? "" : "s"}');
    notifyListeners();
  }


  // ── Part 15: Custom Gallery Start Wallpaper & Media Hub Launcher Icon ──

  Future<void> pickCustomWallpaper() async {
    final res = await NativeBridge.pickWallpaperImage();
    if (res['ok'] == true && res['path'] is String) {
      customWallpaperPath = res['path'] as String;
      wallpaperRev++;
      PaintingBinding.instance.imageCache.clear();
      await saveSettings(immediate: true);
      notify('Custom wallpaper applied');
      notifyListeners();
    } else if ((res['error'] as String?) != 'Cancelled') {
      notify((res['error'] as String?) ?? 'Could not apply wallpaper');
    }
  }

  Future<void> setWallpaperPreset(String presetId) async {
    wallpaperId = presetId;
    if (customWallpaperPath.isNotEmpty) {
      customWallpaperPath = '';
      wallpaperRev++;
    }
    await saveSettings();
    notifyThemeChanged();
  }

  void setWallpaperDimBlur(double dim, double blur) {
    wallpaperDim = dim.clamp(0.0, 0.75);
    wallpaperBlur = blur.clamp(0.0, 20.0);
    unawaited(saveSettings());
    notifyThemeChanged();
  }

  Future<void> applyWallpaperFromUrl(String url) async {
    final path = await StartWallpaperEngine.instance.downloadWallpaperFromUrl(url);
    if (path == null) {
      notify('Could not load wallpaper image');
      return;
    }
    customWallpaperPath = path;
    wallpaperRev++;
    await saveSettings(immediate: true);
    notify('Wallpaper updated');
    notifyThemeChanged();
  }

  Future<void> clearCustomWallpaper() async {
    customWallpaperPath = '';
    wallpaperRev++;
    await NativeBridge.clearWallpaperImage();
    await saveSettings(immediate: true);
    notify('Restored gradient wallpaper');
    notifyListeners();
  }

  Future<void> toggleMediaLauncherIcon(bool enabled) async {
    final ok = await NativeBridge.setMediaLauncherEnabled(enabled);
    if (ok) {
      mediaLauncherEnabled = enabled;
      notify(enabled ? 'Aurex Player icon added to launcher' : 'Aurex Player launcher icon hidden');
      _bumpSettings();
      notifyListeners();
    } else {
      notify('Could not update launcher icon');
    }
  }



  // ── Part 17: Default Browser Role & Custom Tabs Preference ──

  Future<void> refreshDefaultBrowserStatus() async {
    final next = await NativeBridge.isDefaultBrowser();
    if (next != isDefaultBrowser) {
      isDefaultBrowser = next;
      notifyListeners();
    }
  }

  Future<void> requestDefaultBrowser() async {
    await NativeBridge.openDefaultBrowserSettings();
    await refreshDefaultBrowserStatus();
  }





  // ── Part U3: Tab Tools Parity (`mergeDuplicateTabs`, `autoGroupByDomain`, `renameTab`, `renameTabGroup`) ──

  static const Set<String> _dupNoiseParams = {
    'utm_source', 'utm_medium', 'utm_campaign', 'utm_term', 'utm_content', 'utm_id',
    'fbclid', 'gclid', 'dclid', 'msclkid', 'igshid', 'mc_cid', 'mc_eid',
    'si', 'pp', 'feature', 'ref', 'ref_src', 'ref_url', 'spm', 'source',
    'ved', 'ei', 'oq', 'gs_lcrp', 'sxsrf', 'sca_esv', 'uact', 'bih', 'biw', 't',
  };

  static String _canonicalDupKey(BrowserTab t) {
    if (t.isHome) return '__home__';
    final raw = t.url.trim();
    if (raw.isEmpty) return '__home__';
    final uri = Uri.tryParse(raw);
    if (uri == null || uri.host.isEmpty) {
      return raw.toLowerCase().replaceFirst(RegExp(r'/$'), '');
    }
    var host = uri.host.toLowerCase();
    for (final prefix in const ['www.', 'm.', 'mobile.']) {
      if (host.startsWith(prefix) && host.length > prefix.length + 3) {
        host = host.substring(prefix.length);
        break;
      }
    }
    var path = uri.path.replaceAll(RegExp(r'/+'), '/');
    if (path.length > 1 && path.endsWith('/')) {
      path = path.substring(0, path.length - 1);
    }
    if (path.isEmpty) path = '/';

    // Normalize short video share links to match standard watch pages.
    if (host == 'youtu.be' && path.length > 1) {
      return 'yt_watch:${path.substring(1)}';
    }
    if (host == 'youtube.com' && path == '/watch') {
      final v = uri.queryParameters['v'] ?? '';
      if (v.isNotEmpty) {
        final list = uri.queryParameters['list'] ?? '';
        return list.isNotEmpty ? 'yt_watch:$v:$list' : 'yt_watch:$v';
      }
    }

    final kept = <String, String>{};
    uri.queryParameters.forEach((k, v) {
      final kl = k.toLowerCase();
      if (!_dupNoiseParams.contains(kl) && !kl.startsWith('utm_')) {
        kept[kl] = v;
      }
    });
    final sortedKeys = kept.keys.toList()..sort();
    final qs = sortedKeys.map((k) => '$k=${kept[k]}').join('&');
    final frag = (uri.fragment.startsWith('/')) ? '#${uri.fragment}' : '';
    return qs.isEmpty ? '$host$path$frag' : '$host$path?$qs$frag';
  }

  Set<int> _findDuplicateTabIdsToClose(bool incognito) {
    final byKey = <String, List<BrowserTab>>{};
    for (final t in tabs) {
      if (t.incognito != incognito) continue;
      final key = _canonicalDupKey(t);
      if (key.isEmpty) continue;
      byKey.putIfAbsent(key, () => []).add(t);
    }
    final activeId = tabs.isNotEmpty ? activeTab.id : -1;
    final toClose = <int>{};
    for (final group in byKey.values) {
      if (group.length < 2) continue;
      // Keep pinned tabs, else prefer active tab, else most recently used tab.
      group.sort((a, b) {
        if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
        if ((a.id == activeId) != (b.id == activeId)) return a.id == activeId ? -1 : 1;
        return b.lastUsedMs.compareTo(a.lastUsedMs);
      });
      for (var i = 1; i < group.length; i++) {
        if (!group[i].pinned) {
          toClose.add(group[i].id);
        }
      }
    }
    return toClose;
  }

  int duplicateTabCount(bool incognito) => _findDuplicateTabIdsToClose(incognito).length;

  void mergeDuplicateTabs(bool incognito) {
    final toClose = _findDuplicateTabIdsToClose(incognito);
    if (toClose.isEmpty) {
      notify('No duplicate tabs found');
      return;
    }
    bulkCloseTabs(toClose);
    notify('Merged ${toClose.length} duplicate tab${toClose.length == 1 ? "" : "s"}');
  }

  void autoGroupByDomain(bool incognito) {
    if (incognito) return;
    final byHost = <String, List<BrowserTab>>{};
    for (final t in tabs) {
      if (t.incognito || t.isHome || t.pinned) continue;
      final h = hostOfUrl(t.url).replaceFirst('www.', '');
      if (h.isEmpty) continue;
      byHost.putIfAbsent(h, () => []).add(t);
    }
    var groupedCount = 0;
    var colorIdx = tabGroups.length;
    byHost.forEach((host, list) {
      if (list.length < 2) return;
      final label = host.split('.').first;
      final nice = label.isNotEmpty ? (label[0].toUpperCase() + label.substring(1)) : host;
      var group = tabGroups.cast<TabGroup?>().firstWhere(
            (g) => g?.name.toLowerCase() == nice.toLowerCase(),
            orElse: () => null,
          );
      if (group == null) {
        group = TabGroup(
          id: _nextGroupId++,
          name: nice,
          colorValue: const [0xFF0A84FF, 0xFF5E5CE6, 0xFFBF5AF2, 0xFF30D158, 0xFFFF9F0A, 0xFFFF375F, 0xFF32ADE6][colorIdx % 7],
        );
        tabGroups.add(group);
        colorIdx++;
      }
      for (final t in list) {
        t.groupId = group.id;
        groupedCount++;
      }
    });
    if (groupedCount == 0) {
      notify('Open 2+ tabs from the same site to auto-group');
      return;
    }
    unawaited(_persistSession());
    notify('Grouped $groupedCount tabs by domain');
    _bumpTabs();
    notifyListeners();
  }

  void renameTab(BrowserTab tab, String newTitle) {
    tab.customTitle = newTitle.trim();
    if (tab.customTitle.isNotEmpty) tab.title = tab.customTitle;
    unawaited(_persistSession());
    _bumpTabs();
    notifyListeners();
  }

  void renameTabGroup(int groupId, String name, int colorValue, {String? icon}) {
    final clean = name.trim();
    if (clean.isEmpty) return;
    for (final g in tabGroups) {
      if (g.id == groupId) {
        g.name = clean;
        g.colorValue = colorValue;
        if (icon != null && icon.isNotEmpty) g.icon = icon;
        unawaited(_persistSession());
        _bumpTabs();
        notifyListeners();
        return;
      }
    }
  }

  // ── Part 4 Parity: Tab Lifecycle, Memory Stats, Recently Closed, Pinned Menu & Reset ──

  void closeCurrentTab() => closeTab(currentIndex);

  int modeTabCount(bool incognito) => tabs.where((t) => t.incognito == incognito).length;

  int? adjacentModeTabIndex(int delta) {
    if (tabs.length <= 1) return null;
    final cur = activeTab;
    final sameMode = <int>[];
    for (var i = 0; i < tabs.length; i++) {
      if (tabs[i].incognito == cur.incognito) sameMode.add(i);
    }
    if (sameMode.length <= 1) return null;
    final pos = sameMode.indexOf(currentIndex);
    if (pos < 0) return null;
    final step = delta >= 0 ? 1 : -1;
    final nextIdx = sameMode[(pos + step + sameMode.length) % sameMode.length];
    return nextIdx == currentIndex ? null : nextIdx;
  }

  BrowserTab? adjacentModeTab(int delta) {
    final idx = adjacentModeTabIndex(delta);
    return idx == null ? null : tabs[idx];
  }

  bool switchToNextTab() => switchAdjacentModeTab(1);
  bool switchToPrevTab() => switchAdjacentModeTab(-1);

  void togglePinTab(BrowserTab tab) {
    tab.pinned = !tab.pinned;
    unawaited(_persistSession());
    notify(tab.pinned ? 'Tab pinned' : 'Tab unpinned');
    _bumpTabs();
    notifyListeners();
  }

  void assignTabToGroup(BrowserTab tab, int? groupId) {
    tab.groupId = groupId;
    unawaited(_persistSession());
    _bumpTabs();
    notifyListeners();
  }

  BrowserTab openUserNewTab({bool incognito = false}) {
    String url = '';
    if (!incognito && newTabMode == NewTabModes.customUrl) {
      final candidate = normalizeInput(newTabCustomUrl);
      if (candidate.startsWith('http://') || candidate.startsWith('https://')) {
        url = candidate;
      }
    }
    return openNewTab(url: url, incognito: incognito, select: true);
  }

  BrowserTab restoreClosedTab(ClosedTab entry) {
    recentlyClosed.remove(entry);
    final t = openNewTab(url: entry.url, incognito: false, select: true);
    t.title = entry.title;
    if (entry.groupId != null && tabGroups.any((g) => g.id == entry.groupId)) {
      t.groupId = entry.groupId;
    }
    unawaited(_persistSession());
    notify('Restored tab');
    return t;
  }

  void removeClosedTab(ClosedTab entry) {
    recentlyClosed.remove(entry);
    unawaited(_persistSession());
    _bumpTabs();
    notifyListeners();
  }

  void clearRecentlyClosed() {
    if (recentlyClosed.isEmpty) return;
    recentlyClosed.clear();
    unawaited(_persistSession());
    notify('Cleared recently closed tabs');
    _bumpTabs();
    notifyListeners();
  }

  int pruneInactiveTabs({bool force = false}) {
    if (autoCloseTabsDays <= 0) return 0;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (!force && (now - _lastPruneMs) < 300000) return 0;
    _lastPruneMs = now;
    final cutoff = now - autoCloseTabsDays * 86400000;
    final staleIds = <int>{};
    for (final t in tabs) {
      if (t.incognito || t.pinned || t.isHome || t.id == activeTab.id || t.id == splitTabId) continue;
      if (t.lastUsedMs > 0 && t.lastUsedMs < cutoff) staleIds.add(t.id);
    }
    if (staleIds.isEmpty) return 0;
    bulkCloseTabs(staleIds);
    return staleIds.length;
  }

  Future<TabMemStats> tabMemoryStats() async {
    final mem = await MemoryWatchdog.snapshot();
    return TabMemStats(
      activeWebViews: liveWebViewCount,
      sleepingTabs: sleepingTabCount,
      totalTabs: tabs.length,
      appRamMb: mem.appMb,
    );
  }

  bool isMenuActionPinned(MenuAction action) => pinnedMenuActions.contains(action.id);

  void togglePinnedMenuAction(MenuAction action) {
    if (pinnedMenuActions.contains(action.id)) {
      pinnedMenuActions.remove(action.id);
    } else {
      pinnedMenuActions.add(action.id);
    }
    unawaited(saveSettings());
    notifyListeners();
  }

  List<MenuAction> get menuListOrder {
    final out = <MenuAction>[];
    final seen = <String>{};
    for (final id in pinnedMenuActions) {
      final a = MenuAction.byId(id);
      if (a != null && seen.add(a.id)) out.add(a);
    }
    return out;
  }

  List<MenuAction> get hiddenMenuActions {
    final visible = menuListOrder.map((a) => a.id).toSet();
    final out = <MenuAction>[];
    final seen = <String>{};
    for (final id in MenuAction.defaultPinned) {
      if (visible.contains(id)) continue;
      final a = MenuAction.byId(id);
      if (a != null && seen.add(a.id)) out.add(a);
    }
    for (final a in MenuAction.values) {
      if (visible.contains(a.id)) continue;
      if (seen.add(a.id)) out.add(a);
    }
    return out;
  }

  void hideMenuAction(MenuAction action) {
    final ordered = menuListOrder.map((a) => a.id).toList();
    if (!ordered.remove(action.id)) return;
    pinnedMenuActions = ordered;
    unawaited(saveSettings());
    notifyListeners();
  }

  void showMenuAction(MenuAction action) {
    final ordered = menuListOrder.map((a) => a.id).toList();
    if (ordered.contains(action.id)) return;
    final settingsIdx = ordered.indexOf(MenuAction.settings.id);
    if (settingsIdx >= 0) {
      ordered.insert(settingsIdx, action.id);
    } else {
      ordered.add(action.id);
    }
    pinnedMenuActions = ordered;
    unawaited(saveSettings());
    notifyListeners();
  }

  void showAllMenuActions() {
    final ordered = menuListOrder.map((a) => a.id).toList();
    final seen = ordered.toSet();
    final settingsIdx = ordered.indexOf(MenuAction.settings.id);
    var insertAt = settingsIdx >= 0 ? settingsIdx : ordered.length;
    for (final a in hiddenMenuActions) {
      if (seen.add(a.id)) {
        ordered.insert(insertAt, a.id);
        insertAt++;
      }
    }
    pinnedMenuActions = ordered;
    unawaited(saveSettings());
    notify('All menu items shown');
    notifyListeners();
  }

  void reorderMenuList(int oldIndex, int newIndex) {
    final ordered = menuListOrder.map((a) => a.id).toList();
    if (oldIndex < 0 || oldIndex >= ordered.length) return;
    final target = newIndex.clamp(0, ordered.length - 1);
    if (target == oldIndex) return;
    final item = ordered.removeAt(oldIndex);
    ordered.insert(target, item);
    pinnedMenuActions = ordered;
    unawaited(saveSettings());
    notifyListeners();
  }

  void resetMenuOrder() {
    pinnedMenuActions = List<String>.from(MenuAction.defaultPinned);
    unawaited(saveSettings());
    notify('Menu reset to default');
    notifyListeners();
  }

  void movePinnedMenuAction(MenuAction action, int delta) {
    final ordered = menuListOrder.map((a) => a.id).toList();
    final idx = ordered.indexOf(action.id);
    if (idx < 0) return;
    final next = (idx + delta).clamp(0, ordered.length - 1);
    if (next == idx) return;
    ordered.removeAt(idx);
    ordered.insert(next, action.id);
    pinnedMenuActions = ordered;
    unawaited(saveSettings());
    notifyListeners();
  }

  void setHapticsSettings({bool? enabled, int? level}) {
    if (enabled != null) hapticsEnabled = enabled;
    if (level != null) hapticLevel = level.clamp(0, 3);
    HapticsEngine.configure(isEnabled: hapticsEnabled, level: hapticLevel);
    unawaited(saveSettings());
    notifyListeners();
  }

  void setReducedMotion(bool on) {
    if (reducedMotion == on) return;
    reducedMotion = on;
    AurexPerfTier.instance.applyReducedMotion(on);
    unawaited(saveSettings());
    notifyThemeChanged();
  }

  Future<int> mergeSyncEnvelope(Map<String, dynamic> envelope) async {
    var merged = 0;
    final incomingBookmarks = envelope['bookmarks'];
    if (incomingBookmarks is List) {
      final existingUrls = bookmarks.map((b) => b.url).toSet();
      for (final raw in incomingBookmarks) {
        if (raw is Map) {
          try {
            final bm = Bookmark.fromJson(Map<String, dynamic>.from(raw));
            if (bm.url.isNotEmpty && existingUrls.add(bm.url)) {
              bookmarks.add(bm);
              merged++;
            }
          } catch (_) {}
        }
      }
      if (merged > 0) {
        await _persistBookmarks();
      }
    }
    notifyListeners();
    return merged;
  }

  Future<void> resetSettings() async {
    _lastSiteProfileSig.clear();
    themeMode = 0;
    defaultTextZoom = 100;
    pureOled = false;
    glassStrength = 0.55;
    compactUi = false;
    dynamicIsland = true;
    wallpaperId = 'daybreak';
    customWallpaperPath = '';
    wallpaperDim = 0.35;
    wallpaperBlur = 0.0;
    accentColorValue = 0xFF0A84FF;
    darkWeb = true;
    darkWebConfig = DarkWebConfig.defaults;
    barTop = false;
    overlayToolbar = false;
    toolbarRows = 1;
    toolbarLeft = 0;
    floatingSearchFab = false;
    autoHideToolbar = true;
    pullToRefresh = true;
    swipeLinkTabSwitch = true;
    showHomeDate = true;
    showHomeClock = true;
    showHomeSites = true;
    showHomeFrequent = true;
    showRecent = true;
    swipeTabClose = true;
    holdTabsNewTab = true;
    holdBookmarkList = true;
    holdNewTabPrivate = true;
    holdMenuSettings = true;
    toolbarItems = List<String>.from(kDefaultToolbarItems);
    pinnedMenuActions = List<String>.from(MenuAction.defaultPinned);
    tabViewMode = 0;
    tabsBottom = false;
    quickTabCards = false;
    keepBackPageLoaded = true;
    autoCloseTabsDays = 0;
    newTabMode = NewTabModes.startPage;
    newTabCustomUrl = '';
    hapticsEnabled = true;
    hapticLevel = 3;
    reducedMotion = false;
    openInApps = true;
    openInWebApps = true;
    networkAware = true;
    searchEngineIndex = 0;
    dohProviderId = 0;
    customDohUrl = '';
    adblock = true;
    popupGuard = true;
    stripTrackers = true;
    httpsOnly = false;
    fingerprintShield = true;
    gpcEnabled = true;
    dnt = true;
    thirdPartyCookies = false;
    permAutoResetDays = 30;
    videoDetect = true;
    videoDownload = true;
    mediaFab = true;
    autoLandscape = true;
    defaultVideoQuality = 0;
    saveOnlineVideoHistory = true;
    alwaysBestQuality = false;
    wifiOnlyDownloads = false;
    downloadSpeedLimitKbps = 0;
    maxDownloadParts = 0;
    maxConcurrentDownloads = 3;
    downloadScheduleMode = 0;
    sponsorBlock = true;
    sponsorBlockEngine.enabled = true;
    backgroundPlay = true;
    autoPip = true;
    lockPrivateTabs = false;
    tabHibernationEnabled = true;
    customTabsEnabled = true;
    instantOpenLinks = true;
    autoDismissCookies = true;
    clearOnExitHistory = false;
    clearOnExitCookies = false;
    clearOnExitCache = false;
    HapticsEngine.configure(isEnabled: true, level: 3);
    AurexPerfTier.instance.applyReducedMotion(false);
    await SiteDesktopPrefs.clearAll();
    await PlayerPrefsEngine.instance.reset();
    await SiteQualityPrefs.setDefault(0);
    await MediaVisibilityPrefs.setEnabled(true);
    mediaShowInGallery = true;
    downloads.showInGallery = true;
    siteDesktopOn.clear();
    siteDesktopOff.clear();
    siteZoomMap.clear();
    siteUaPresetMap.clear();
    siteCustomUaMap.clear();
    await NativeBridge.configureDoh(0, '');
    pushPrivacyFlagsToAllTabs();
    await saveSettings(immediate: true);
    notify('Settings reset to defaults');
    notifyThemeChanged();
  }

  // ── Hide Distracting Items (Distraction Control) ─────────────────────────
  void startDistractionMode(BrowserTab tab) {
    if (tab.isHome || !tab.url.startsWith('http')) {
      notify('Open a webpage first');
      return;
    }
    final host = DistractionStore.hostKey(hostOfUrl(tab.url));
    if (host.isEmpty) {
      notify('Open a webpage first');
      return;
    }
    AppLog.crumb('Distraction', 'start host=${tab.incognito ? "<private>" : host}');
    if (distractionSession != null) {
      finishDistractionMode(silent: true);
    }
    distractionSession = DistractionSession(
      tabId: tab.id,
      host: host,
      incognito: tab.incognito,
    );
    final css = distractions.cssFor(host, tab.incognito);
    final wv = webControllers[tab.id];
    if (wv != null) {
      var bottomSafePx = 166;
      try {
        final views = WidgetsBinding.instance.platformDispatcher.views;
        if (views.isNotEmpty) {
          final v = views.first;
          final dpr = v.devicePixelRatio > 0 ? v.devicePixelRatio : 1.0;
          final navBottomDp = v.viewPadding.bottom / dpr;
          // DistractionHud = toolbarBottom(navBottomDp+10) + SafeArea(navBottomDp) + pad(14) + pill(56)
          // plus half Hide button height (20) + 18dp clear breathing room above the bar.
          bottomSafePx = (navBottomDp * 2 + 80 + 38).round().clamp(132, 224);
        }
      } catch (_) {}
      unawaited(wv.evaluateJs(DistractionJs.enterPickerJs(css, bottomSafePx: bottomSafePx)));
    }
    notifyListeners();
  }

  void finishDistractionMode({bool silent = false}) {
    final s = distractionSession;
    if (s == null) return;
    distractionSession = null;
    final wv = webControllers[s.tabId];
    if (wv != null) {
      unawaited(wv.evaluateJs(DistractionJs.exitPickerJs));
    }
    barVisibleNotifier.value = true;
    notifyListeners();
    if (!silent && s.undoStack.isNotEmpty) {
      final n = s.undoStack.length;
      notify(n == 1 ? '1 item hidden' : '$n items hidden');
    }
  }

  void onDistractionElementSelected(BrowserTab tab, bool canExpand, bool canShrink) {
    final s = distractionSession;
    if (s == null || s.tabId != tab.id) return;
    s.hasSelection = true;
    s.canExpand = canExpand;
    s.canShrink = canShrink;
    s.hudVisible = true;
    notifyListeners();
  }

  void onDistractionSelectionCleared(BrowserTab tab) {
    final s = distractionSession;
    if (s == null || s.tabId != tab.id) return;
    s.hasSelection = false;
    s.canExpand = false;
    s.canShrink = false;
    notifyListeners();
  }

  void onDistractionElementHidden(
    BrowserTab tab,
    String selector,
    String label,
    bool isModal,
  ) {
    final host = DistractionStore.hostKey(hostOfUrl(tab.url));
    if (host.isEmpty || !DistractionStore.isSafeSelector(selector)) return;
    final item = HiddenItem(
      selector: selector,
      label: label.isEmpty ? 'Hidden item' : label,
      isModal: isModal,
      addedAt: DateTime.now().millisecondsSinceEpoch,
    );
    final added = distractions.add(host, item, tab.incognito);
    final s = distractionSession;
    if (s != null && s.tabId == tab.id) {
      s.hasSelection = false;
      s.canExpand = false;
      s.canShrink = false;
      s.hudVisible = true;
      if (added) {
        s.undoStack.remove(selector);
        s.undoStack.add(selector);
      }
    }
    _applyDistractionCssToMatchingTabs(host, tab.incognito);
    notifyListeners();
  }

  void hideSelectedDistraction() {
    final s = distractionSession;
    if (s == null || !s.hasSelection) return;
    final wv = webControllers[s.tabId];
    if (wv != null) {
      unawaited(wv.evaluateJs(DistractionJs.hideNowJs));
    }
  }

  void expandDistractionSelection() {
    final s = distractionSession;
    if (s == null) return;
    final wv = webControllers[s.tabId];
    if (wv != null) {
      unawaited(wv.evaluateJs(DistractionJs.expandJs));
    }
  }

  void shrinkDistractionSelection() {
    final s = distractionSession;
    if (s == null) return;
    final wv = webControllers[s.tabId];
    if (wv != null) {
      unawaited(wv.evaluateJs(DistractionJs.shrinkJs));
    }
  }

  void undoLastHiddenItem() {
    final s = distractionSession;
    if (s == null) return;
    final String sel;
    if (s.undoStack.isNotEmpty) {
      sel = s.undoStack.removeLast();
    } else {
      final existing = distractions.itemsFor(s.host, s.incognito);
      if (existing.isEmpty) return;
      sel = existing.last.selector;
    }
    if (!distractions.remove(s.host, sel, s.incognito)) return;
    _applyDistractionCssToMatchingTabs(s.host, s.incognito, revealSelector: sel);
    notifyListeners();
    notify('Item restored');
  }

  void revertHiddenItem(String host, String selector, bool incognito) {
    final h = DistractionStore.hostKey(host);
    if (h.isEmpty) return;
    if (!distractions.remove(h, selector, incognito)) return;
    final s = distractionSession;
    if (s != null && s.host == h && s.incognito == incognito) {
      s.undoStack.remove(selector);
    }
    _applyDistractionCssToMatchingTabs(h, incognito, revealSelector: selector);
    notifyListeners();
  }

  void restoreAllHiddenItems(String host, bool incognito) {
    final h = DistractionStore.hostKey(host);
    if (h.isEmpty) return;
    final existing = List<HiddenItem>.from(distractions.itemsFor(h, incognito));
    final removed = distractions.clearHost(h, incognito);
    if (removed == 0) return;
    final s = distractionSession;
    if (s != null && s.host == h && s.incognito == incognito) {
      s.undoStack.clear();
    }
    for (final t in tabs) {
      if (t.isHome || t.incognito != incognito) continue;
      if (DistractionStore.hostKey(hostOfUrl(t.url)) != h) continue;
      final wv = webControllers[t.id];
      if (wv == null) continue;
      unawaited(wv.evaluateJs(DistractionJs.applyCssJs('')));
      for (final item in existing) {
        unawaited(wv.evaluateJs(DistractionJs.revealSelectorJs(item.selector)));
      }
    }
    notifyListeners();
    notify(removed == 1 ? 'Restored 1 item' : 'Restored $removed items');
  }

  void clearAllHiddenItems() {
    final persistent = distractions.allPersistentEntries();
    distractions.clearAll();
    final s = distractionSession;
    if (s != null) {
      s.undoStack.clear();
    }
    for (final t in tabs) {
      if (t.isHome) continue;
      final wv = webControllers[t.id];
      if (wv == null) continue;
      unawaited(wv.evaluateJs(DistractionJs.applyCssJs('')));
      final h = DistractionStore.hostKey(hostOfUrl(t.url));
      for (final entry in persistent) {
        if (entry.key == h) {
          for (final item in entry.value) {
            unawaited(wv.evaluateJs(DistractionJs.revealSelectorJs(item.selector)));
          }
        }
      }
    }
    notifyListeners();
    notify('Cleared all hidden items');
  }

  void _applyDistractionCssToMatchingTabs(
    String host,
    bool incognito, {
    String? revealSelector,
  }) {
    final h = DistractionStore.hostKey(host);
    if (h.isEmpty) return;
    final css = distractions.cssFor(h, incognito);
    for (final t in tabs) {
      if (t.isHome || t.incognito != incognito) continue;
      if (DistractionStore.hostKey(hostOfUrl(t.url)) != h) continue;
      final wv = webControllers[t.id];
      if (wv == null) continue;
      unawaited(wv.evaluateJs(DistractionJs.applyCssJs(css)));
      if (revealSelector != null && revealSelector.isNotEmpty) {
        unawaited(wv.evaluateJs(DistractionJs.revealSelectorJs(revealSelector)));
      }
    }
  }

}
