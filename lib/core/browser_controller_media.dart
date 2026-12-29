part of 'browser_controller.dart';

/// Media state, PiP, Continue Watching, Online Watch, Video Vault, Audio Player & Playlists.
extension BrowserControllerMedia on BrowserController {
  // ── Part 5: Media State, Background Play, System PiP, Media3 Player & SponsorBlock ──

  void onSubtitleDetected(BrowserTab tab, String url) {
    if (tab.subtitleUrls.contains(url)) return;
    tab.subtitleUrls.insert(0, url);
    if (tab.subtitleUrls.length > 10) tab.subtitleUrls.removeLast();
    mediaRevision.value++;
  }

  void _bindMediaCoordinator() {
    final mc = MediaCoordinator.instance;
    mc.onPauseAllBrowserMedia = ({required bool dismissCard}) {
      for (final c in webControllers.values) {
        c.mediaControl('pause');
      }
      if (dismissCard) {
        unawaited(NativeBridge.syncMediaPipState(
          playingVideo: false,
          autoPip: false,
          bgNotif: false,
          title: '',
          subtitle: '',
          playing: false,
        ));
      }
    };
    mc.onCloseInlinePip = () {
      if (inlinePip != null) {
        if (inlinePip!.isLiveWeb &&
            mc.activeOwner == MediaOwner.browser &&
            mc.activeBrowserTabId == inlinePip!.liveWebTabId) {
          return;
        }
        inlinePip = null;
        notifyListeners();
      }
    };
    mc.onStopAudioEngine = () {
      if (audioState.active) unawaited(NativeBridge.audioStop());
    };
    mc.onDismissMediaNotification = () {
      unawaited(NativeBridge.syncMediaPipState(
        playingVideo: false,
        autoPip: false,
        bgNotif: false,
        title: '',
        subtitle: '',
        playing: false,
      ));
    };
  }

  void stopAllMedia() {
    MediaCoordinator.instance.stopAll();
    notify('All media stopped');
  }

  Future<void> setMediaVisibilityInGallery(bool on) async {
    mediaShowInGallery = on;
    downloads.showInGallery = on;
    await MediaVisibilityPrefs.setEnabled(on);
    notify(on ? 'Downloads visible in Gallery' : 'Downloads hidden from Gallery');
    notifyListeners();
  }

  void setMiniPipWidthFrac(double frac) {
    final next = frac.clamp(0.0, 1.0);
    if ((miniPipWidthFrac - next).abs() < 0.005) return;
    miniPipWidthFrac = next;
    unawaited(saveSettings());
    notifyListeners();
  }

  void setMiniPipPositionFrac(double xFrac, double yFrac) {
    final nx = xFrac.clamp(0.0, 1.0);
    final ny = yFrac.clamp(0.0, 1.0);
    if ((miniPipPosXFrac - nx).abs() < 0.004 && (miniPipPosYFrac - ny).abs() < 0.004) return;
    miniPipPosXFrac = nx;
    miniPipPosYFrac = ny;
    unawaited(saveSettings());
  }

  void setAutoLandscape(bool on) {
    autoLandscape = on;
    unawaited(PlayerPrefsEngine.instance.setAutoLandscape(on));
    unawaited(saveSettings());
    notifyListeners();
  }

  Future<void> applyPageAutoQuality(BrowserTab tab, {bool forceReset = false}) async {
    if (tab.isHome || tab.url.isEmpty || HostPolicy.isHandsOffHost(tab.url)) return;
    await SiteQualityPrefs.load();
    final want = SiteQualityPrefs.effectiveHeight(tab.url);
    if (want <= 0 && !forceReset) return;
    final js = MediaToolsEngine.pageAutoQualityScript(want, forceReset: forceReset);
    webControllers[tab.id]?.evaluateJs(js);
  }

  String resolveMediaThumbUrl(BrowserTab tab) {
    final cached = SocialMediaExtractor.peekCached(tab.url)?.thumbnailUrl.trim() ?? '';
    if (cached.startsWith('http://') || cached.startsWith('https://')) return cached;
    final ytId = MediaToolsEngine.ytThumbIdOf(tab.url);
    if (ytId != null && ytId.isNotEmpty) {
      return MediaToolsEngine.ytThumbCandidates(ytId).last;
    }
    return '';
  }


  void _syncAutoplayGuards() {
    bool hasActiveOwner = false;
    int ownerTabId = -1;
    if (audioState.active && audioState.playing) {
      hasActiveOwner = true;
      ownerTabId = -1;
    } else if (inlinePip != null && inlinePip!.isLiveWeb && inlinePip!.liveWebTabId != null) {
      final pid = inlinePip!.liveWebTabId!;
      final pipPlaying = PipController.instance.snapshot.playing ||
          tabs.any((t) => t.id == pid && t.mediaState.playing);
      if (pipPlaying) {
        hasActiveOwner = true;
        ownerTabId = pid;
      }
    }
    if (!hasActiveOwner && webAudioPillTabId != null) {
      final pillTab = webAudioPillTab;
      if (pillTab != null && pillTab.mediaState.playing) {
        hasActiveOwner = true;
        ownerTabId = pillTab.id;
      }
    }
    if (!hasActiveOwner) {
      for (final t in tabs) {
        if (t.mediaState.playing) {
          hasActiveOwner = true;
          ownerTabId = t.id;
          break;
        }
      }
    }
    for (final entry in webControllers.entries) {
      final shouldBlock = hasActiveOwner && entry.key != ownerTabId;
      if (_autoplayGuardState[entry.key] != shouldBlock) {
        _autoplayGuardState[entry.key] = shouldBlock;
        unawaited(entry.value.setAutoplayGuard(shouldBlock));
      }
    }
  }

  static bool _isGenericSiteTitle(String title, String pageUrl) {
    final s = title.trim().toLowerCase();
    if (s.isEmpty) return true;
    final uri = Uri.tryParse(pageUrl);
    final rawHost = (uri?.host ?? '').toLowerCase();
    if (rawHost.isEmpty) return false;
    final h = rawHost.replaceFirst(RegExp(r'^(www|m)\.'), '');
    if (s == h || s == rawHost) return true;
    const tlds = <String>{
      'com', 'org', 'net', 'io', 'co', 'in', 'app', 'tv', 'me', 'fm',
      'uk', 'de', 'fr', 'jp', 'kr', 'br', 'au', 'ca', 'www', 'm',
    };
    final parts = h
        .split('.')
        .where((x) => x.length > 1 && !tlds.contains(x))
        .toList();
    if (parts.isEmpty) return false;
    final tokens = s
        .replaceAll(RegExp(r'[^a-z0-9]+'), ' ')
        .trim()
        .split(RegExp(r'\s+'))
        .where((x) => x.isNotEmpty)
        .toList();
    if (tokens.isEmpty) return true;
    if (tokens.join() == parts.join()) return true;
    return tokens.every(parts.contains);
  }

  void onPipVideoState(
    BrowserTab tab,
    int state, {
    int width = 0,
    int height = 0,
    bool audible = true,
    double durationSec = 0.0,
  }) {
    tab.pipVideoState = state;
    if (width > 0 && height > 0) {
      tab.videoWidth = width;
      tab.videoHeight = height;
    }
    if (BrowserController.isBrowseFeedPage(tab.url)) return;
    if (state == 1) {
      final cur = tab.mediaState;
      onPageMediaState(
        tab,
        cur.copyWith(
          playing: true,
          hasVideo: true,
          durationSec: durationSec > 0 ? durationSec : cur.durationSec,
          title: cur.title.isNotEmpty ? cur.title : tab.displayTitle,
          userInitiated: true,
        ),
      );
    } else if ((state == 2 || state == 0) && tab.mediaState.playing) {
      final cur = tab.mediaState;
      onPageMediaState(
        tab,
        cur.copyWith(
          playing: false,
          hasVideo: state == 2 ? cur.hasVideo : false,
        ),
      );
    }
  }

  void onPageMediaState(BrowserTab tab, PageMediaState rawState) {
    var st = (BrowserController.isBrowseFeedPage(tab.url) && (rawState.hasVideo || rawState.playing))
        ? PageMediaState.empty
        : rawState;
    if (tab.pipVideoState == 1 && !st.playing && !st.hasVideo && !BrowserController.isBrowseFeedPage(tab.url)) {
      // Video is actively playing inside an embedded iframe (reported via PIP_JS);
      // never let top-frame empty MEDIA_TRACKER_JS reports wipe out PiP/notification state.
      st = st.copyWith(
        playing: true,
        hasVideo: true,
        durationSec: st.durationSec > 0 ? st.durationSec : tab.mediaState.durationSec,
        title: st.title.isNotEmpty ? st.title : (tab.mediaState.title.isNotEmpty ? tab.mediaState.title : tab.displayTitle),
        userInitiated: true,
      );
    }
    final opt = _optimisticMediaPlay[tab.id];
    if (opt != null) {
      if (st.playing == opt.wantPlaying || DateTime.now().isAfter(opt.until)) {
        _optimisticMediaPlay.remove(tab.id);
      } else {
        // Ignore stale pre-tap playing status while our explicit play/pause command settles
        st = st.copyWith(playing: opt.wantPlaying);
      }
    }
    final bool startingPlayback = st.playing && !tab.mediaState.playing;
    if (startingPlayback) {
      final bool otherAudioPill = webAudioPillTabId != null &&
          webAudioPillTabId != tab.id &&
          (webAudioPillTab?.mediaState.playing == true);
      final bool otherPip = inlinePip != null &&
          inlinePip!.liveWebTabId != tab.id &&
          (PipController.instance.snapshot.playing ||
              tabs.any((x) => x.id == inlinePip!.liveWebTabId && x.mediaState.playing));
      final bool nativeAudioPlaying = audioState.active && audioState.playing;
      final bool otherPlayingTab = tabs.any((x) => x.id != tab.id && x.mediaState.playing);
      final bool hasOtherPlaying = otherAudioPill || otherPip || nativeAudioPlaying || otherPlayingTab;
      // Only suppress background/hidden/non-video autoplay when another tab owns playback.
      // A visibly rendered video on the currently active foreground tab is intentional and must be allowed to take over.
      final bool isVisibleFgVideo = tab.id == activeTab.id && st.hasVideo;
      if (hasOtherPlaying && !st.userInitiated && !isVisibleFgVideo) {
        // Non-intentional autoplay / decorative media while another media is actively playing: suppress cleanly.
        _autoplayGuardState[tab.id] = true;
        final wv = webControllers[tab.id];
        if (wv != null) {
          unawaited(wv.setAutoplayGuard(true));
          unawaited(wv.mediaControl('pause'));
        }
        return;
      }
      if (_autoplayGuardState[tab.id] == true) {
        _autoplayGuardState[tab.id] = false;
        unawaited(webControllers[tab.id]?.setAutoplayGuard(false));
      }
    }
    PipController.instance.recordTabVideoPlayback(
      tab.id,
      playingVideo: st.playing && st.hasVideo,
    );
    if (startingPlayback) {
      if (inlinePip != null && inlinePip!.liveWebTabId != tab.id) {
        closeInlineMiniPip(resumePage: false);
      }
      if (webAudioPillTabId != null && webAudioPillTabId != tab.id) {
        closeWebAudioPill(pauseMedia: true);
      }
      // Strict cross-tab mutual exclusion: pause every other tab that is currently playing media.
      for (final other in tabs) {
        if (other.id == tab.id) continue;
        if (other.mediaState.playing) {
          _optimisticMediaPlay[other.id] = (
            wantPlaying: false,
            until: DateTime.now().add(const Duration(milliseconds: 1200)),
          );
          other.mediaState = other.mediaState.copyWith(playing: false);
          unawaited(webControllers[other.id]?.mediaControl('pause'));
        }
      }
      MediaCoordinator.instance.claim(MediaOwner.browser, browserTabId: tab.id);
      if (st.hasVideo) unawaited(applyPageAutoQuality(tab));
    } else if (!st.playing && tab.mediaState.playing) {
      MediaCoordinator.instance.releaseIfOwner(MediaOwner.browser, browserTabId: tab.id);
    }
    final prev = tab.mediaState;
    final bool sameDuration = (prev.durationSec > 0 && st.durationSec > 0)
        ? (st.durationSec - prev.durationSec).abs() <= 1.5
        : (prev.durationSec <= 0 && st.durationSec <= 0);
    final bool restarted = prev.currentTimeSec >= 5.0 && st.currentTimeSec < 2.5;
    final bool sameTrack = prev.hasActiveMedia && st.hasActiveMedia && sameDuration && !restarted;
    if (sameTrack) {
      final bool prevTitleReal = prev.title.trim().isNotEmpty &&
          !_isGenericSiteTitle(prev.title, tab.url);
      final bool nextTitleGeneric = st.title.trim().isEmpty ||
          (_isGenericSiteTitle(st.title, tab.url) && st.artist.trim().isEmpty);
      final String stabilizedTitle = (prevTitleReal && nextTitleGeneric) ? prev.title : st.title;
      final bool switchedTrackTitle = prevTitleReal &&
          !nextTitleGeneric &&
          stabilizedTitle.trim() != prev.title.trim();
      final String stabilizedArtist = (!switchedTrackTitle && st.artist.trim().isEmpty && prev.artist.trim().isNotEmpty)
          ? prev.artist
          : st.artist;
      final String stabilizedArt = (!switchedTrackTitle && st.artworkUrl.trim().isEmpty && prev.artworkUrl.trim().isNotEmpty)
          ? prev.artworkUrl
          : st.artworkUrl;
      if (stabilizedTitle != st.title ||
          stabilizedArtist != st.artist ||
          stabilizedArt != st.artworkUrl) {
        st = st.copyWith(
          title: stabilizedTitle,
          artist: stabilizedArtist,
          artworkUrl: stabilizedArt,
        );
      }
    }
    tab.mediaState = st;
    if (prev.playing != st.playing) {
      _syncAutoplayGuards();
    }

    final isPipTab = inlinePip?.liveWebTabId == tab.id;
    final isAudioPillTab = webAudioPillTabId == tab.id;
    final isWebAudioPlayerTab = webAudioPlayerTabId == tab.id;
    if (isPipTab) {
      PipController.instance.updatePlayback(
        playing: st.playing,
        hasNext: PipController.hasNextHintForUrl(tab.url),
      );
    }

    if (tab.id == activeTab.id || isPipTab || isAudioPillTab || isWebAudioPlayerTab || st.playing) {
      final titleText = st.title.isNotEmpty ? st.title : tab.displayTitle;
      syncActiveTabPipState();
      if (sponsorBlockEngine.enabled && (st.playing || st.hasVideo)) {
        _ensureSponsorBlockSelfHeal(tab);
        if (st.playing) {
          _checkSponsorBlockForTab(tab, st.currentTimeSec);
        }
      }
      if (!tab.incognito && st.durationSec >= 15.0 && st.currentTimeSec >= 5.0 && tab.url.startsWith('http')) {
        if (st.hasVideo) {
          final live = _bestLiveStreamForTab(tab);
          _recordOnlineWatch(
            pageUrl: tab.url,
            title: titleText,
            posSec: st.currentTimeSec,
            durSec: st.durationSec,
            thumbnailUrl: resolveMediaThumbUrl(tab),
            streamUrl: live?.streamUrl ?? '',
            audioUrl: live?.audioUrl ?? '',
            ua: live?.ua ?? '',
            referer: live?.referer ?? '',
            origin: live?.origin ?? '',
            cookie: live?.cookie ?? '',
            isHls: live?.isHls,
            isDash: live?.isDash,
            qualityTag: live?.qualityTag ?? '',
          );
        } else {
          final liveAudio = _bestLiveAudioStreamForTab(tab);
          _recordOnlineAudio(
            pageUrl: tab.url,
            title: titleText,
            posSec: st.currentTimeSec,
            durSec: st.durationSec,
            thumbnailUrl: resolveMediaThumbUrl(tab),
            streamUrl: liveAudio?.streamUrl ?? '',
            audioUrl: liveAudio?.audioUrl ?? '',
            ua: liveAudio?.ua ?? '',
            referer: liveAudio?.referer ?? '',
            origin: liveAudio?.origin ?? '',
            cookie: liveAudio?.cookie ?? '',
            isHls: liveAudio?.isHls,
            isDash: liveAudio?.isDash,
            qualityTag: liveAudio?.qualityTag ?? '',
          );
        }
      }
    }
    final liveAudioUiChanged = (isAudioPillTab || isWebAudioPlayerTab) &&
        (prev.currentTimeSec.floor() != st.currentTimeSec.floor() ||
            prev.durationSec.floor() != st.durationSec.floor() ||
            prev.title != st.title ||
            prev.artist != st.artist ||
            prev.artworkUrl != st.artworkUrl ||
            prev.rate != st.rate);
    final presenceChanged = prev.hasActiveMedia != st.hasActiveMedia || prev.hasVideo != st.hasVideo;
    if (mediaDockOpen || prev.playing != st.playing || presenceChanged || liveAudioUiChanged) {
      mediaRevision.value++;
    }
  }

  void onSpaUrlChanged(BrowserTab tab, String url, String title, bool canBack, bool canForward) {
    final prevKey = BrowserController._canonicalHistoryKey(tab.url);
    final nextKey = BrowserController._canonicalHistoryKey(url);
    final prevHost = hostOfUrl(tab.url);
    final nextHost = hostOfUrl(url);
    final prevTitle = tab.title.trim();
    final prevVid = SponsorBlockEngine.extractYoutubeVideoId(tab.url);
    final nextVid = SponsorBlockEngine.extractYoutubeVideoId(url);
    final hadMedia = tab.detectedStreams.isNotEmpty || tab.ytCapturedStreams.isNotEmpty;
    if (url.isNotEmpty) tab.url = url;
    final incomingTitle = title.trim();
    if (prevKey != nextKey && (incomingTitle.isEmpty || incomingTitle == prevTitle)) {
      // SPA navigation fired before document.title updated — avoid copying the previous page's title.
      tab.title = '';
    } else if (incomingTitle.isNotEmpty && !BrowserController._isErrorPageTitle(incomingTitle)) {
      tab.title = incomingTitle;
    }
    tab.canGoBack = canBack;
    tab.canGoForward = canForward;
    if (prevVid != nextVid) {
      tab.skippedSbUuids.clear();
      tab.detectedStreams.clear();
      tab.ytCapturedStreams.clear();
      tab.subtitleUrls.clear();
      if (nextVid == null && BrowserController.isBrowseFeedPage(url)) {
        tab.mediaState = PageMediaState.empty;
        tab.pipVideoState = 0;
        syncActiveTabPipState(force: true);
      }
      prefetchSponsorBlockIfYoutube(tab);
      scheduleMediaPrefetch(tab);
    }
    syncSiteProfileForTab(tab);
    if (prevHost != nextHost && tab.pageErrorCode == 0 && tab.pageErrorMessage == null) {
      unawaited(applyDarkEngineToTab(tab));
    }
    if (!tab.incognito && url.startsWith('http') && tab.pageErrorCode == 0 && tab.pageErrorMessage == null) {
      recordHistory(url, tab.displayTitle);
    }
    if (tab.id == focusedTab.id) {
      toolbarRevision.value++;
    }
    if (hadMedia && prevVid != nextVid) {
      mediaRevision.value++;
      _bumpTabs();
    }
  }

  void scheduleMediaPrefetch(BrowserTab tab) {
    _mediaPrefetchTimer?.cancel();
    if (!videoDownload || tab.incognito || tab.isHome) return;
    final url = tab.url;
    if (!SocialMediaExtractor.isSupportedVideoPage(url)) return;
    _mediaPrefetchTimer = Timer(const Duration(milliseconds: 400), () async {
      if (tab.url != url || tab.isHome || tab.incognito || !videoDownload) return;
      if (await NetworkAdvisor.isSlowOrDataSaver()) return;
      unawaited(SocialMediaExtractor.extractRichForPage(
        url,
        webController: webControllers[tab.id],
        sniffedStreams: tab.ytCapturedStreams,
      ).then((extracted) {
        if (tab.url != url || tab.isHome || tab.incognito) return;
        final vids = extracted.choices.where((c) => !c.isAudioOnly && c.url.startsWith('http')).toList();
        if (vids.isEmpty) return;
        vids.sort((a, b) => b.height.compareTo(a.height));
        final best = vids.firstWhere((c) => c.height <= 1080, orElse: () => vids.first);
        unawaited(NativeBridge.prewarmPlayer(
          url: best.url,
          audioUrl: best.audioUrl,
          ua: best.ua,
          referer: best.referer.isNotEmpty ? best.referer : url,
          origin: best.origin,
          cookie: best.cookie,
          isHls: best.isHls,
          isDash: best.isDash,
          startPosMs: (tab.mediaState.currentTimeSec * 1000).round(),
        ));
      }).catchError((_) {}));
    });
  }


  void _ensureSponsorBlockSelfHeal(BrowserTab tab) {
    final vid = SponsorBlockEngine.extractYoutubeVideoId(tab.url);
    if (vid == null) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    final last = _sbHealLastMs[tab.id] ?? 0;
    if (now - last < 450) return;
    _sbHealLastMs[tab.id] = now;
    prefetchSponsorBlockIfYoutube(tab, onlyIfMissing: true);
  }

  void prefetchSponsorBlockIfYoutube(BrowserTab tab, {bool onlyIfMissing = false}) {
    final wv = webControllers[tab.id];
    if (!sponsorBlockEngine.enabled) {
      if (wv != null && SponsorBlockEngine.extractYoutubeVideoId(tab.url) != null) {
        unawaited(wv.evaluateJs(SponsorBlockEngine.clearJs));
      }
      return;
    }
    final vid = SponsorBlockEngine.extractYoutubeVideoId(tab.url);
    if (vid == null) {
      if (tab.url.contains('youtube.com') || tab.url.contains('youtu.be')) {
        sponsorBlockEngine.prewarmConnection();
      }
      return;
    }
    if (!sponsorBlockEngine.skipShorts && tab.url.toLowerCase().contains('/shorts/')) return;
    // Fast-path: if segments are already cached, inject immediately without waiting a Future turn.
    final cached = sponsorBlockEngine.peekSegments(vid);
    if (cached != null) {
      if (wv != null) {
        if (cached.isEmpty) {
          if (!onlyIfMissing) unawaited(wv.evaluateJs(SponsorBlockEngine.clearJs));
        } else {
          unawaited(wv.evaluateJs(sponsorBlockEngine.buildWebInjectScript(vid, cached, onlyIfMissing: onlyIfMissing)));
        }
      }
      return;
    }
    unawaited(sponsorBlockEngine.fetchSegments(vid).then((segs) {
      final liveWv = webControllers[tab.id];
      if (liveWv == null || SponsorBlockEngine.extractYoutubeVideoId(tab.url) != vid) return;
      if (segs.isEmpty) {
        if (!onlyIfMissing) unawaited(liveWv.evaluateJs(SponsorBlockEngine.clearJs));
      } else {
        final script = sponsorBlockEngine.buildWebInjectScript(vid, segs, onlyIfMissing: onlyIfMissing);
        unawaited(liveWv.evaluateJs(script));
        // Safety re-inject if fetch resolved before Chromium committed the new document.
        Future<void>.delayed(const Duration(milliseconds: 180), () {
          final curWv = webControllers[tab.id];
          if (curWv == null || SponsorBlockEngine.extractYoutubeVideoId(tab.url) != vid) return;
          unawaited(curWv.evaluateJs(sponsorBlockEngine.buildWebInjectScript(vid, segs, onlyIfMissing: true)));
        });
      }
    }));
  }

  void refreshSponsorBlockOnOpenTabs() {
    for (final t in tabs) {
      if (t.isHome || t.isSleeping) continue;
      final vid = SponsorBlockEngine.extractYoutubeVideoId(t.url);
      if (vid == null) continue;
      if (!sponsorBlockEngine.enabled) {
        unawaited(webControllers[t.id]?.evaluateJs(SponsorBlockEngine.clearJs));
      } else {
        prefetchSponsorBlockIfYoutube(t);
      }
    }
    notifyListeners();
  }

  void _checkSponsorBlockForTab(BrowserTab tab, double currentSec) {
    if (inInlineWebPlayer) return;
    final vid = SponsorBlockEngine.extractYoutubeVideoId(tab.url);
    if (vid == null) return;
    final segs = sponsorBlockEngine.peekSegments(vid);
    if (segs == null) {
      prefetchSponsorBlockIfYoutube(tab);
      return;
    }
    for (final seg in segs) {
      if (currentSec >= seg.startSec && currentSec < seg.endSec - 0.8) {
        final action = sponsorBlockEngine.actionOf(seg.category);
        if (action == SbAction.off || action == SbAction.show) continue;
        final cat = SbCategory.byId(seg.category);
        final label = cat?.title ?? 'Segment';
        final colorVal = cat?.colorValue ?? 0xFF00D400;

        if (action == SbAction.skip) {
          if (tab.skippedSbUuids.contains(seg.uuid)) return;
          tab.skippedSbUuids.add(seg.uuid);
          webControllers[tab.id]?.mediaControl('seekTo', value: seg.endSec);
          sponsorBlockEngine.recordSkip(seg.duration);
          if (sponsorBlockEngine.showToast) {
            _showSbNotice(SbSkipNotice(
              label: 'Skipped $label',
              backToSec: seg.startSec,
              skipToSec: seg.endSec,
              manualPrompt: false,
              colorValue: colorVal,
              uuid: seg.uuid,
              category: seg.category,
              durationSec: seg.duration,
            ));
          }
          return;
        } else if (action == SbAction.manual) {
          if (tab.skippedSbUuids.contains(seg.uuid)) return;
          if (sbSkipNotice?.manualPrompt != true || sbSkipNotice?.uuid != seg.uuid) {
            _showSbNotice(SbSkipNotice(
              label: 'Skip $label',
              backToSec: seg.startSec,
              skipToSec: seg.endSec,
              manualPrompt: true,
              colorValue: colorVal,
              uuid: seg.uuid,
              category: seg.category,
              durationSec: seg.duration,
            ));
          }
          return;
        }
      }
    }
  }

  void onJsSponsorSkipped(BrowserTab tab, Map<String, dynamic> data) {
    final uuid = (data['uuid'] as String?) ?? '';
    final durSec = (data['durSec'] as num?)?.toDouble() ?? 0.0;
    final backToSec = (data['backToSec'] as num?)?.toDouble() ?? 0.0;
    final skipToSec = (data['skipToSec'] as num?)?.toDouble() ?? 0.0;
    final category = (data['category'] as String?) ?? 'sponsor';
    final rawLabel = (data['label'] as String?) ?? '';
    final showToast = (data['showToast'] as bool?) ?? sponsorBlockEngine.showToast;

    if (uuid.isNotEmpty) {
      if (tab.skippedSbUuids.contains(uuid)) return;
      tab.skippedSbUuids.add(uuid);
    }
    sponsorBlockEngine.recordSkip(durSec);
    if (!showToast || !sponsorBlockEngine.showToast || inInlineWebPlayer) return;
    if (tab.id != focusedTab.id) return;

    final cat = SbCategory.byId(category);
    final label = rawLabel.isNotEmpty ? rawLabel : (cat?.title ?? 'Sponsor');
    final colorVal = cat?.colorValue ?? 0xFF00D400;
    _showSbNotice(SbSkipNotice(
      label: 'Skipped $label',
      backToSec: backToSec,
      skipToSec: skipToSec,
      manualPrompt: false,
      colorValue: colorVal,
      uuid: uuid,
      category: category,
      durationSec: durSec,
    ));
  }

  void _showSbNotice(SbSkipNotice notice) {
    sbSkipNotice = notice;
    notifyListeners();
    _sbNoticeTimer?.cancel();
    _sbNoticeTimer = Timer(const Duration(seconds: 5), () {
      sbSkipNotice = null;
      notifyListeners();
    });
  }

  void dismissSbNotice() {
    if (sbSkipNotice == null) return;
    sbSkipNotice = null;
    _sbNoticeTimer?.cancel();
    notifyListeners();
  }

  void handleSbNoticeAction() {
    final n = sbSkipNotice;
    if (n == null) return;
    sbSkipNotice = null;
    _sbNoticeTimer?.cancel();
    if (n.manualPrompt) {
      if (n.uuid.isNotEmpty) activeTab.skippedSbUuids.add(n.uuid);
      webControllers[activeTab.id]?.mediaControl('seekTo', value: n.skipToSec);
      final dur = n.durationSec > 0 ? n.durationSec : (n.skipToSec - n.backToSec).clamp(0.0, 600.0);
      sponsorBlockEngine.recordSkip(dur);
    } else {
      if (n.uuid.isNotEmpty) activeTab.skippedSbUuids.add(n.uuid);
      webControllers[activeTab.id]?.mediaControl('seekTo', value: n.backToSec);
    }
    notifyListeners();
  }

  void openVideoPlayer(VideoPlayerLaunchRequest req) {
    if (req.queue.isEmpty) return;
    if (inlinePip != null) {
      inlinePip = null;
      PipController.instance.close();
    }
    final idx = req.startIndex.clamp(0, req.queue.length - 1);
    final entry = req.queue[idx];
    if (entry.url.isNotEmpty) {
      final startPos = (!entry.isLocal || PlayerPrefsEngine.instance.config.resumePlayback)
          ? entry.startPosMs
          : 0;
      unawaited(NativeBridge.prewarmPlayer(
        url: entry.url,
        audioUrl: entry.audioUrl,
        ua: entry.ua,
        referer: entry.referer,
        origin: entry.origin,
        cookie: entry.cookie,
        isHls: entry.isHls,
        isDash: entry.isDash,
        startPosMs: startPos,
      ));
    }
    MediaCoordinator.instance.claim(
      MediaOwner.playerVideo,
      suppressCard: req.secure,
    );
    pendingVideoPlayer = req;
    notifyListeners();
  }

  void setAudioPlayerScreenOpen(bool open) {
    if (audioPlayerScreenOpen == open) return;
    audioPlayerScreenOpen = open;
    if (!open && webAudioPlayerTabId != null) {
      webAudioPlayerTabId = null;
    }
    notifyListeners();
  }

  void openConnectedWebAudioPlayer(BrowserTab tab) {
    if (tab.isHome || inPipMode) return;
    if (audioState.active) {
      unawaited(NativeBridge.audioStop());
      MediaCoordinator.instance.releaseIfOwner(MediaOwner.audioEngine);
    }
    webAudioPlayerTabId = tab.id;
    pendingOpenAudioPlayer = true;
    mediaRevision.value++;
    notifyListeners();
  }

  void closeConnectedWebAudioPlayer() {
    if (webAudioPlayerTabId == null) return;
    webAudioPlayerTabId = null;
    mediaRevision.value++;
    notifyListeners();
  }

  Future<void> openAudioInAurexPlayer({
    required String url,
    required String title,
    String artist = '',
    String ua = '',
    String referer = '',
    String origin = '',
    String cookie = '',
    bool isHls = false,
    bool isDash = false,
    String thumbnailUrl = '',
    String pageUrl = '',
    int startPosMs = 0,
    BrowserTab? tab,
  }) async {
    if (url.trim().isEmpty) return;
    webAudioPlayerTabId = null;
    if (tab != null) {
      unawaited(webControllers[tab.id]?.mediaControl('pause'));
    }
    if (inlinePip != null) {
      inlinePip = null;
      PipController.instance.close();
    }
    if (webAudioPillTabId != null) {
      webAudioPillTabId = null;
      _webAudioPillCameFromPip = false;
      _floatingMediaFromRoute = false;
      _syncAutoplayGuards();
    }
    final effPage = pageUrl.trim().isNotEmpty ? pageUrl.trim() : (tab?.url ?? '');
    final effThumb = thumbnailUrl.trim().isNotEmpty
        ? thumbnailUrl.trim()
        : (tab != null ? resolveMediaThumbUrl(tab) : '');
    if (effThumb.isNotEmpty || effPage.isNotEmpty) {
      _nativeAudioMetaByUri[url] = (thumbnailUrl: effThumb, pageUrl: effPage);
    }
    await playAudioQueue(
      [
        AudioTrackItem(
          uri: url,
          title: title.trim().isNotEmpty ? title.trim() : 'Audio',
          artist: artist.trim().isNotEmpty ? artist.trim() : 'Aurex Audio',
          ua: ua,
          referer: referer,
          origin: origin,
          cookie: cookie,
          isHls: isHls,
          isDash: isDash,
          thumbnailUrl: effThumb,
          pageUrl: effPage,
        ),
      ],
      startPositionMs: startPosMs,
    );
    pendingOpenAudioPlayer = true;
    notifyListeners();
  }

  Future<PlayerSyncInfo?> captureTabSyncForPlayer(BrowserTab tab, {bool keep = false, bool captureFrame = true}) {
    return PlayerSyncEngine.instance.capture(
      tabId: tab.id,
      web: webControllers[tab.id],
      keep: keep,
      captureFrame: captureFrame,
    );
  }

  Future<void> openStreamInMedia3(BrowserTab tab, DetectedStream stream, {int startPosMs = 0}) async {
    if ((!tab.mediaState.hasVideo && tab.mediaState.playing) || isAudioStreamUrl(stream.url, kind: stream.kind)) {
      final kindUp = stream.kind.toUpperCase();
      final lowUrl = stream.url.toLowerCase();
      await openAudioInAurexPlayer(
        url: stream.url,
        title: VideoPageEngine.cleanTitle(tab.displayTitle),
        artist: hostOfUrl(tab.url).replaceFirst('www.', ''),
        ua: stream.ua,
        referer: stream.referer.isNotEmpty ? stream.referer : tab.url,
        origin: stream.origin,
        cookie: stream.cookie,
        isHls: kindUp == 'HLS' || lowUrl.contains('.m3u8'),
        isDash: kindUp == 'DASH' || lowUrl.contains('.mpd'),
        tab: tab,
      );
      return;
    }
    final sync = await captureTabSyncForPlayer(tab, keep: true, captureFrame: true);
    if (sync == null) webControllers[tab.id]?.mediaControl('pause');
    final effPos = startPosMs > 0
        ? startPosMs
        : ((sync != null && !sync.live && sync.posMs > 0) ? sync.posMs : 0);
    final effDur = (sync != null && sync.durationMs > 0) ? sync.durationMs : 0;
    final effThumb = resolveMediaThumbUrl(tab);
    if (!tab.incognito && tab.url.startsWith('http')) {
      updateOnlineWatchStreamSnapshot(
        pageUrl: tab.url,
        streamUrl: stream.url,
        ua: stream.ua,
        referer: stream.referer.isNotEmpty ? stream.referer : tab.url,
        origin: stream.origin,
        cookie: stream.cookie,
        isHls: stream.kind == 'HLS',
        isDash: stream.kind == 'DASH',
        qualityTag: stream.kind,
        thumbnailUrl: effThumb,
      );
    }
    openVideoPlayer(
      VideoPlayerLaunchRequest(
        queue: [
          VideoQueueEntry(
            url: stream.url,
            pageUrl: tab.url,
            title: tab.displayTitle,
            folder: hostOfUrl(tab.url).replaceFirst('www.', ''),
            qualityTag: stream.kind,
            posterUrl: effThumb,
            durationMs: effDur,
            ua: stream.ua,
            referer: stream.referer.isNotEmpty ? stream.referer : tab.url,
            origin: stream.origin,
            cookie: stream.cookie,
            subtitleUrl: tab.subtitleUrls.isNotEmpty ? tab.subtitleUrls.first : '',
            subtitleTracks: [
              for (int i = 0; i < tab.subtitleUrls.length; i++)
                MediaTrackOption(
                  label: SubtitleEngine.labelFromUrl(tab.subtitleUrls[i], i),
                  url: tab.subtitleUrls[i],
                ),
            ],
            startPosMs: effPos,
            isLocal: false,
            isHls: stream.kind == 'HLS',
            isDash: stream.kind == 'DASH',
            videoWidth: sync?.videoWidth ?? 0,
            videoHeight: sync?.videoHeight ?? 0,
          ),
        ],
        incognito: tab.incognito,
        bgPlay: backgroundPlay,
      ),
    );
  }

  Future<void> openChoiceInAurexPlayer({
    required BrowserTab tab,
    required MediaQualityChoice choice,
    List<MediaQualityChoice> allChoices = const [],
    String? title,
    String? pageUrl,
    int durationSec = 0,
    int startPosMs = 0,
    bool captureSync = true,
  }) async {
    PlayerSyncInfo? sync;
    if (captureSync) {
      sync = await captureTabSyncForPlayer(tab, keep: true, captureFrame: true);
    }
    if (sync == null) webControllers[tab.id]?.mediaControl('pause');
    final effPos = startPosMs > 0
        ? startPosMs
        : ((sync != null && !sync.live && sync.posMs > 0) ? sync.posMs : 0);
    final effDur = durationSec > 0
        ? durationSec * 1000
        : ((sync != null && sync.durationMs > 0) ? sync.durationMs : 0);
    final effPage = (pageUrl != null && pageUrl.isNotEmpty) ? pageUrl : tab.url;
    final effTitle = (title != null && title.trim().isNotEmpty)
        ? title.trim()
        : VideoPageEngine.cleanTitle(tab.displayTitle);
    if (choice.isAudioOnly || (!tab.mediaState.hasVideo && tab.mediaState.playing) || isAudioStreamUrl(choice.url)) {
      final audioStreamUrl = choice.audioUrl.isNotEmpty ? choice.audioUrl : choice.url;
      await openAudioInAurexPlayer(
        url: audioStreamUrl,
        title: effTitle,
        artist: hostOfUrl(effPage).replaceFirst('www.', ''),
        ua: choice.ua,
        referer: choice.referer.isNotEmpty ? choice.referer : effPage,
        origin: choice.origin,
        cookie: choice.cookie,
        isHls: choice.isHls,
        isDash: choice.isDash,
        tab: tab,
      );
      return;
    }
    final effThumb = resolveMediaThumbUrl(tab);
    if (!tab.incognito && effPage.startsWith('http')) {
      updateOnlineWatchStreamSnapshot(
        pageUrl: effPage,
        streamUrl: choice.url,
        audioUrl: choice.audioUrl,
        ua: choice.ua,
        referer: choice.referer.isNotEmpty ? choice.referer : effPage,
        origin: choice.origin,
        cookie: choice.cookie,
        isHls: choice.isHls,
        isDash: choice.isDash,
        qualityTag: choice.label,
        thumbnailUrl: effThumb,
      );
    }
    openVideoPlayer(
      VideoPlayerLaunchRequest(
        queue: [
          VideoQueueEntry(
            url: choice.url,
            audioUrl: choice.audioUrl,
            pageUrl: effPage,
            title: effTitle,
            folder: hostOfUrl(effPage).replaceFirst('www.', ''),
            qualityTag: choice.label,
            posterUrl: effThumb,
            durationMs: effDur,
            ua: choice.ua,
            referer: choice.referer.isNotEmpty ? choice.referer : effPage,
            origin: choice.origin,
            cookie: choice.cookie,
            subtitleUrl: tab.subtitleUrls.isNotEmpty
                ? tab.subtitleUrls.first
                : (choice.subtitleTracks.isNotEmpty ? choice.subtitleTracks.first.url : ''),
            subtitleTracks: [
              ...choice.subtitleTracks,
              for (int i = 0; i < tab.subtitleUrls.length; i++)
                if (!choice.subtitleTracks.any((s) => s.url == tab.subtitleUrls[i]))
                  MediaTrackOption(
                    label: SubtitleEngine.labelFromUrl(tab.subtitleUrls[i], i),
                    url: tab.subtitleUrls[i],
                  ),
            ],
            startPosMs: effPos,
            isLocal: false,
            isHls: choice.isHls,
            isDash: choice.isDash,
            videoWidth: sync?.videoWidth ?? 0,
            videoHeight: sync?.videoHeight ?? 0,
            streamChoices: allChoices.isNotEmpty ? allChoices : [choice],
          ),
        ],
        incognito: tab.incognito,
        bgPlay: backgroundPlay,
      ),
    );
  }

  MediaQualityChoice pickBestPlayableChoice(List<MediaQualityChoice> choices, String pageUrl) =>
      _pickBestPlayableChoice(choices, pageUrl);

  MediaQualityChoice _pickBestPlayableChoice(List<MediaQualityChoice> choices, String pageUrl) {
    final videos = choices.where((c) => !c.isAudioOnly).toList();
    if (videos.isEmpty) return choices.first;
    final prefH = SiteQualityPrefs.effectiveHeight(pageUrl);
    if (prefH > 0) {
      final exact = videos.where((c) => c.height == prefH).toList();
      if (exact.isNotEmpty) return exact.first;
      final atOrBelow = videos.where((c) => c.height > 0 && c.height <= prefH).toList()
        ..sort((a, b) => b.height.compareTo(a.height));
      if (atOrBelow.isNotEmpty) return atOrBelow.first;
    }
    videos.sort((a, b) => b.height.compareTo(a.height));
    return videos.first;
  }

  Future<bool> openPageInAurexPlayer(
    BrowserTab tab, {
    int startPosMs = 0,
    MediaQualityChoice? preferredChoice,
    bool forceRefresh = false,
  }) async {
    if (tab.isHome) return false;
    await SiteQualityPrefs.load();
    final wv = webControllers[tab.id];

    if (!forceRefresh && preferredChoice == null) {
      final cached = SocialMediaExtractor.peekCached(tab.url);
      final audioMode = !tab.mediaState.hasVideo && tab.mediaState.playing;
      if (cached != null && (audioMode ? cached.choices.isNotEmpty : cached.choices.any((c) => !c.isAudioOnly))) {
        final audioChoices = cached.choices.where((c) => c.isAudioOnly).toList();
        final picked = (audioMode && audioChoices.isNotEmpty)
            ? audioChoices.first
            : _pickBestPlayableChoice(cached.choices, tab.url);
        await openChoiceInAurexPlayer(
          tab: tab,
          choice: picked,
          allChoices: cached.choices,
          title: cached.title.isNotEmpty ? cached.title : tab.displayTitle,
          pageUrl: tab.url,
          durationSec: cached.durationSec,
          startPosMs: startPosMs,
          captureSync: !audioMode,
        );
        return true;
      }

      if (!SocialMediaExtractor.isYouTubeVideoUrl(tab.url) && tab.detectedStreams.isNotEmpty) {
        final top = tab.detectedStreams.first;
        final isVideoKind = top.kind == 'HLS' || top.kind == 'DASH' || top.kind == 'MP4' || top.kind == 'WEBM';
        final notTiny = top.sizeBytes <= 0 || top.sizeBytes >= 256 * 1024;
        if (isVideoKind && notTiny) {
          await openStreamInMedia3(tab, top, startPosMs: startPosMs);
          return true;
        }
      }
    }

    final live = await VideoPageEngine.resolveLive(
      fallbackUrl: tab.url,
      fallbackTitle: tab.displayTitle,
      webController: wv,
    );
    final combinedSniffed = <DetectedStream>[
      ...tab.ytCapturedStreams,
      ...tab.detectedStreams,
    ];
    final extracted = await SocialMediaExtractor.extractRichForPage(
      live.url,
      webController: wv,
      sniffedStreams: combinedSniffed,
      forceRefresh: forceRefresh,
    );

    final allChoices = <MediaQualityChoice>[];
    final seen = <String>{};
    for (final c in extracted.choices) {
      if (seen.add('${c.url}|${c.audioUrl}|${c.isAudioOnly}')) {
        allChoices.add(c);
      }
    }

    Future<void> absorbSniffedParallel(List<DetectedStream> list) async {
      if (list.isEmpty) return;
      final batches = await Future.wait<List<MediaQualityChoice>>(
        list.take(5).map((s) => downloads.inspectStreamQualities(s).catchError((_) => const <MediaQualityChoice>[])),
      );
      for (final batch in batches) {
        for (final c in batch) {
          if (seen.add('${c.url}|${c.audioUrl}|${c.isAudioOnly}')) {
            allChoices.add(c);
          }
        }
      }
    }

    final hasRichYt = allChoices.any((c) => !c.isAudioOnly && c.height >= 480) || allChoices.length > 1;
    final skipSniffed = extracted.isYouTube && hasRichYt;
    if (!skipSniffed) {
      await absorbSniffedParallel(tab.detectedStreams);
    }

    if (allChoices.isEmpty && tab.detectedStreams.isEmpty && wv != null && !forceRefresh) {
      unawaited(wv.mediaControl('play'));
      await Future<void>.delayed(const Duration(milliseconds: 1150));
      if (tab.detectedStreams.isNotEmpty) {
        await absorbSniffedParallel(tab.detectedStreams);
      }
      if (allChoices.isEmpty) {
        final retry = await SocialMediaExtractor.extractRichForPage(
          live.url,
          webController: wv,
          sniffedStreams: [...tab.ytCapturedStreams, ...tab.detectedStreams],
          forceRefresh: true,
        );
        for (final c in retry.choices) {
          if (seen.add('${c.url}|${c.audioUrl}|${c.isAudioOnly}')) {
            allChoices.add(c);
          }
        }
      }
    }

    if (allChoices.isEmpty) {
      if (tab.detectedStreams.isNotEmpty) {
        await openStreamInMedia3(tab, tab.detectedStreams.first, startPosMs: startPosMs);
        return true;
      }
      return false;
    }

    final picked = preferredChoice ?? _pickBestPlayableChoice(allChoices, live.url);
    await openChoiceInAurexPlayer(
      tab: tab,
      choice: picked,
      allChoices: allChoices,
      title: extracted.title.isNotEmpty ? extracted.title : live.title,
      pageUrl: live.url,
      durationSec: extracted.durationSec,
      startPosMs: startPosMs,
      captureSync: true,
    );
    return true;
  }

  LocalResumeEntry? resumeForLocalMedia(LocalMediaItem item) {
    LocalResumeEntry? best;
    void consider(LocalResumeEntry? e) {
      if (e == null || e.posMs <= 2000) return;
      if (e.durMs > 10000 && e.posMs >= (e.durMs * 0.95).round()) return;
      if (best == null || e.ts >= best!.ts) best = e;
    }

    consider(localResumeMap[item.uri]);
    if (item.filePath.isNotEmpty) {
      consider(localResumeMap[item.filePath]);
    }
    final fnLower = item.fileName.trim().toLowerCase();
    if (fnLower.isNotEmpty) {
      final suffix = '/$fnLower';
      localResumeMap.forEach((k, v) {
        final kl = k.trim().toLowerCase();
        if (kl == fnLower || kl.endsWith(suffix)) {
          consider(v);
        }
      });
    }
    return best;
  }

  int _savedLocalResumePosMs(List<String> keys, {String fileName = ''}) {
    LocalResumeEntry? best;
    void consider(LocalResumeEntry? entry) {
      if (entry == null || entry.posMs <= 2000) return;
      if (entry.durMs > 10000 && entry.posMs >= (entry.durMs * 0.95).round()) return;
      if (best == null || entry.ts >= best!.ts) best = entry;
    }

    for (final raw in keys) {
      final k = raw.trim();
      if (k.isEmpty) continue;
      consider(localResumeMap[k]);
    }
    final fnLower = fileName.trim().toLowerCase();
    if (fnLower.isNotEmpty) {
      for (final v in localVideos) {
        if (v.fileName.trim().toLowerCase() == fnLower) {
          consider(resumeForLocalMedia(v));
        }
      }
      final suffix = '/$fnLower';
      localResumeMap.forEach((k, v) {
        final kl = k.trim().toLowerCase();
        if (kl == fnLower || kl.endsWith(suffix)) {
          consider(v);
        }
      });
    }
    return best?.posMs ?? 0;
  }

  void recordLocalResume(String key, int posMs, int durMs) {
    final k = key.trim();
    if (k.isEmpty || durMs <= 10000) return;
    if (posMs < 2000 || posMs >= (durMs * 0.95).round()) {
      if (localResumeMap.remove(k) != null) {
        notifyListeners();
      }
      return;
    }
    localResumeMap[k] = LocalResumeEntry(
      posMs: posMs,
      durMs: durMs,
      ts: DateTime.now().millisecondsSinceEpoch,
    );
    notifyListeners();
  }

  Future<void> openLocalFileInMedia3(DownloadItem d) async {
    if (d.status != DlStatus.done) {
      notify('Wait for download to finish');
      return;
    }
    final hasFinalFile = d.filePath.isNotEmpty && await File(d.filePath).exists();
    final playTarget = hasFinalFile
        ? d.filePath
        : (d.publicUri.isNotEmpty ? d.publicUri : d.filePath);
    if (playTarget.isEmpty && d.fileName.isEmpty) {
      notify('Downloaded file not found on device');
      return;
    }
    final resumePos = _savedLocalResumePosMs([playTarget, d.filePath, d.publicUri], fileName: d.fileName);
    LocalMediaItem? matchedMeta;
    final fnLower = d.fileName.trim().toLowerCase();
    for (final v in localVideos) {
      if ((d.filePath.isNotEmpty && v.filePath == d.filePath) ||
          (d.publicUri.isNotEmpty && v.uri == d.publicUri) ||
          (fnLower.isNotEmpty && v.fileName.trim().toLowerCase() == fnLower)) {
        matchedMeta = v;
        break;
      }
    }
    openVideoPlayer(
      VideoPlayerLaunchRequest(
        queue: [
          VideoQueueEntry(
            url: playTarget,
            fallbackPath: d.filePath,
            fileName: d.fileName,
            title: d.fileName,
            folder: 'Downloads',
            qualityTag: d.qualityLabel.isNotEmpty ? d.qualityLabel : (matchedMeta?.resTag ?? ''),
            durationMs: matchedMeta?.durationMs ?? 0,
            resumeKey: playTarget,
            startPosMs: resumePos,
            isLocal: true,
            videoWidth: matchedMeta?.width ?? 0,
            videoHeight: matchedMeta?.height ?? 0,
          ),
        ],
        bgPlay: backgroundPlay,
      ),
    );
  }

  Future<void> triggerSystemPip() async {
    final ok = await NativeBridge.enterBrowserPip();
    if (!ok) notify('Picture-in-Picture is not available right now');
  }


  // ── Part 6: Media Hub (Local Videos/Audio, Continue Watching, Online Watch) & Private Video Vault ──

  Future<void> _loadOnlineWatchHistory(SharedPreferences sp) async {
    saveOnlineVideoHistory = sp.getBool('saveOnlineVideoHistory') ?? sp.getBool('save_online_watch_v1') ?? true;
    mediaSortMode = (sp.getInt('media_sort_mode_v1') ?? 0).clamp(0, 3);
    mediaSortAsc = sp.getBool('media_sort_asc_v1') ?? (mediaSortMode == 1);
    favoriteMediaUris.addAll(sp.getStringList('fav_media_uris_v1') ?? const []);
    for (final isVid in [true, false]) {
      final rawPl = sp.getString(isVid ? 'video_playlists_v1' : 'audio_playlists_v1');
      if (rawPl == null || rawPl.isEmpty) continue;
      try {
        final target = isVid ? videoPlaylists : audioPlaylists;
        for (final entry in (await decodeJsonAsync(rawPl) as List).whereType<Map>()) {
          final pl = MediaPlaylist.fromJson(Map<String, dynamic>.from(entry));
          if (pl.id.isNotEmpty) target.add(pl);
        }
      } catch (_) {}
    }
    final raw = sp.getString('online_watch_v1');
    if (raw != null && raw.isNotEmpty) {
      try {
        final list = await decodeJsonAsync(raw) as List;
        onlineWatchHistory.addAll(
          list.whereType<Map>().map((m) => OnlineWatchItem.fromJson(Map<String, dynamic>.from(m))),
        );
        if (_dedupeOnlineHistoryList(onlineWatchHistory)) {
          unawaited(_persistOnlineWatchHistory());
        }
      } catch (_) {}
    }
    final rawAud = sp.getString('online_audio_v1');
    if (rawAud != null && rawAud.isNotEmpty) {
      try {
        final list = await decodeJsonAsync(rawAud) as List;
        onlineAudioHistory.addAll(
          list.whereType<Map>().map((m) => OnlineWatchItem.fromJson(Map<String, dynamic>.from(m))),
        );
        if (_dedupeOnlineHistoryList(onlineAudioHistory)) {
          unawaited(_persistOnlineAudioHistory());
        }
      } catch (_) {}
    }
    final rawLocAud = sp.getString('local_audio_resume_v1');
    if (rawLocAud != null && rawLocAud.isNotEmpty) {
      try {
        final map = await decodeJsonAsync(rawLocAud) as Map;
        map.forEach((k, v) {
          if (k is String && v is Map) {
            final entry = LocalResumeEntry(
              posMs: (v['posMs'] as num?)?.toInt() ?? 0,
              durMs: (v['durMs'] as num?)?.toInt() ?? 0,
              ts: (v['ts'] as num?)?.toInt() ?? 0,
            );
            if (entry.posMs > 2000 && entry.durMs > 10000) {
              localAudioResumeMap[k] = entry;
              localResumeMap[k] = entry;
            }
          }
        });
      } catch (_) {}
    }
  }

  Future<void> _persistOnlineWatchHistory() async {
    final sp = await AurexPrefs.get();
    await sp.setString('online_watch_v1', jsonEncode(onlineWatchHistory.take(40).map((e) => e.toJson()).toList()));
    await sp.setStringList('fav_media_uris_v1', favoriteMediaUris.toList());
  }

  Future<void> _persistOnlineAudioHistory() async {
    final sp = await AurexPrefs.get();
    await sp.setString('online_audio_v1', jsonEncode(onlineAudioHistory.take(40).map((e) => e.toJson()).toList()));
  }

  Future<void> _persistLocalAudioResumeMap() async {
    final sp = await AurexPrefs.get();
    final payload = <String, Map<String, int>>{};
    final entries = localAudioResumeMap.entries.toList()
      ..sort((a, b) => b.value.ts.compareTo(a.value.ts));
    for (final e in entries.take(60)) {
      payload[e.key] = {'posMs': e.value.posMs, 'durMs': e.value.durMs, 'ts': e.value.ts};
    }
    await sp.setString('local_audio_resume_v1', jsonEncode(payload));
  }


  Future<void> setSaveOnlineVideoHistory(bool enabled) async {
    saveOnlineVideoHistory = enabled;
    final sp = await AurexPrefs.get();
    await sp.setBool('saveOnlineVideoHistory', enabled);
    await sp.setBool('save_online_watch_v1', enabled);
    _bumpSettings();
    notifyListeners();
  }

  Future<void> setMediaSort(int mode, {bool? ascending}) async {
    final clamped = mode.clamp(0, 3);
    mediaSortMode = clamped;
    mediaSortAsc = ascending ?? (clamped == 1);
    final sp = await AurexPrefs.get();
    await sp.setInt('media_sort_mode_v1', mediaSortMode);
    await sp.setBool('media_sort_asc_v1', mediaSortAsc);
    notifyListeners();
  }

  void recordOnlineWatchProgress({
    required String pageUrl,
    required String title,
    required double posSec,
    required double durSec,
    String thumbnailUrl = '',
    String streamUrl = '',
    String audioUrl = '',
    String ua = '',
    String referer = '',
    String origin = '',
    String cookie = '',
    bool? isHls,
    bool? isDash,
    String qualityTag = '',
    bool force = false,
  }) {
    _recordOnlineWatch(
      pageUrl: pageUrl,
      title: title,
      posSec: posSec,
      durSec: durSec,
      thumbnailUrl: thumbnailUrl,
      streamUrl: streamUrl,
      audioUrl: audioUrl,
      ua: ua,
      referer: referer,
      origin: origin,
      cookie: cookie,
      isHls: isHls,
      isDash: isDash,
      qualityTag: qualityTag,
      force: force,
    );
  }

  static const Set<String> _ephemeralWatchParams = {
    't', 'time', 'start', 'si', 'pp', 'feature', 'fbclid', 'gclid',
    'ref', 'source', 'token', 'sig', 'signature', 'expires', 'exp',
    'e', 'md5', 'hash', 'auth', 'key', 'hdntl', 'hdnea', 'session',
    'sid', 'ts', 'timestamp', '_', 'ab_channel', 'list', 'index',
  };

  static const Set<String> _genericWatchTitles = {
    'video', 'watch', 'stream', 'player', 'untitled', 'index',
    'youtube', 'movie', 'episode', 'media', 'download', 'file',
  };

  String canonicalWatchUrlKey(String rawUrl) {
    final clean = rawUrl.split('#').first.trim();
    if (clean.isEmpty) return '';
    final uri = Uri.tryParse(clean);
    if (uri == null || uri.host.isEmpty) return clean.toLowerCase();
    var host = uri.host.toLowerCase();
    if (host.startsWith('www.')) host = host.substring(4);
    if (host.startsWith('m.')) host = host.substring(2);
    if (host.startsWith('mobile.')) host = host.substring(7);
    if (host == 'youtube.com' || host == 'youtu.be' || host == 'youtube-nocookie.com') {
      String? ytId;
      if (host == 'youtu.be') {
        ytId = uri.pathSegments.isNotEmpty ? uri.pathSegments.first : null;
      } else if (uri.queryParameters['v']?.isNotEmpty == true) {
        ytId = uri.queryParameters['v'];
      } else if (uri.pathSegments.length >= 2 &&
          const {'shorts', 'embed', 'live', 'v'}.contains(uri.pathSegments.first)) {
        ytId = uri.pathSegments[1];
      }
      if (ytId != null && ytId.trim().isNotEmpty) {
        return 'yt:${ytId.trim()}';
      }
    }
    var path = uri.path;
    if (path.length > 1 && path.endsWith('/')) path = path.substring(0, path.length - 1);
    final kept = <String>[];
    final keys = uri.queryParameters.keys.toList()..sort();
    for (final k in keys) {
      final lk = k.toLowerCase();
      if (lk.startsWith('utm_') || _ephemeralWatchParams.contains(lk)) continue;
      final val = uri.queryParameters[k] ?? '';
      kept.add('$lk=$val');
    }
    return kept.isEmpty ? '$host$path' : '$host$path?${kept.join('&')}';
  }

  String canonicalWatchTitleKey(String rawTitle, {String fallbackUrl = ''}) {
    var t = rawTitle.trim().toLowerCase();
    if (t.isEmpty) return '';
    t = t.replaceAll(RegExp(r'\s*[-|]\s*youtube$'), '');
    t = t.replaceAll(RegExp(r'\.(mp4|mkv|webm|m4v|avi|mov|m3u8|mpd|mp3|m4a|flac|aac|ogg|opus)$'), '');
    t = t.replaceAll(RegExp(r'[\._\-]+'), ' ');
    t = t.replaceAll(RegExp(r'\s+'), ' ').trim();
    if (t.length < 6 || _genericWatchTitles.contains(t)) return '';
    if (fallbackUrl.isNotEmpty) {
      final h = hostOfUrl(fallbackUrl).toLowerCase().replaceFirst('www.', '');
      if (t == h) return '';
    }
    return t;
  }

  bool _isSameOnlineWatchItem(
    OnlineWatchItem existing, {
    required String normUrl,
    required String title,
    required double durSec,
  }) {
    if (existing.pageUrl == normUrl) return true;
    final kA = canonicalWatchUrlKey(existing.pageUrl);
    final kB = canonicalWatchUrlKey(normUrl);
    if (kA.isNotEmpty && kA == kB) return true;
    final tA = canonicalWatchTitleKey(existing.title, fallbackUrl: existing.pageUrl);
    final tB = canonicalWatchTitleKey(title, fallbackUrl: normUrl);
    if (tA.isNotEmpty && tA == tB) {
      if (existing.durationSec <= 0 || durSec <= 0) return true;
      final minD = existing.durationSec < durSec ? existing.durationSec : durSec;
      final tol = minD * 0.03 < 15.0 ? 15.0 : minD * 0.03;
      if ((existing.durationSec - durSec).abs() <= tol) return true;
    }
    return false;
  }

  bool _dedupeOnlineHistoryList(List<OnlineWatchItem> list) {
    if (list.length <= 1) return false;
    final before = list.length;
    list.sort((a, b) => b.updatedAtMs.compareTo(a.updatedAtMs));
    final kept = <OnlineWatchItem>[];
    for (final item in list) {
      final dup = kept.any((k) => _isSameOnlineWatchItem(
            k,
            normUrl: item.pageUrl.split('#').first,
            title: item.title,
            durSec: item.durationSec,
          ));
      if (!dup) kept.add(item);
    }
    if (kept.length == before) return false;
    list
      ..clear()
      ..addAll(kept);
    return true;
  }

  void _recordOnlineWatch({
    required String pageUrl,
    required String title,
    required double posSec,
    required double durSec,
    String thumbnailUrl = '',
    String streamUrl = '',
    String audioUrl = '',
    String ua = '',
    String referer = '',
    String origin = '',
    String cookie = '',
    bool? isHls,
    bool? isDash,
    String qualityTag = '',
    bool force = false,
  }) {
    if (!saveOnlineVideoHistory) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (!force && now - _lastOnlineWatchSaveMs < 3500) return;
    _lastOnlineWatchSaveMs = now;
    final normUrl = pageUrl.split('#').first;
    final resolvedTitle = title.isNotEmpty ? title : hostOfUrl(normUrl);
    final finished = durSec > 0 && posSec >= durSec * 0.96;
    OnlineWatchItem? prev;
    for (final existing in onlineWatchHistory) {
      if (_isSameOnlineWatchItem(existing, normUrl: normUrl, title: resolvedTitle, durSec: durSec)) {
        prev = existing;
        break;
      }
    }
    final resolvedThumb = thumbnailUrl.trim().isNotEmpty
        ? thumbnailUrl.trim()
        : (prev?.thumbnailUrl ?? '');
    final hasNewStream = streamUrl.trim().isNotEmpty;
    onlineWatchHistory.removeWhere(
      (e) => _isSameOnlineWatchItem(e, normUrl: normUrl, title: resolvedTitle, durSec: durSec),
    );
    if (!finished && posSec >= 1.0) {
      onlineWatchHistory.insert(
        0,
        OnlineWatchItem(
          pageUrl: normUrl,
          title: resolvedTitle,
          positionSec: posSec,
          durationSec: durSec,
          updatedAtMs: now,
          thumbnailUrl: resolvedThumb,
          streamUrl: hasNewStream ? streamUrl.trim() : (prev?.streamUrl ?? ''),
          audioUrl: hasNewStream ? audioUrl.trim() : (prev?.audioUrl ?? ''),
          ua: hasNewStream ? ua : (prev?.ua ?? ''),
          referer: hasNewStream
              ? (referer.isNotEmpty ? referer : normUrl)
              : (prev?.referer ?? ''),
          origin: hasNewStream ? origin : (prev?.origin ?? ''),
          cookie: hasNewStream ? cookie : (prev?.cookie ?? ''),
          isHls: hasNewStream ? (isHls ?? false) : (prev?.isHls ?? false),
          isDash: hasNewStream ? (isDash ?? false) : (prev?.isDash ?? false),
          qualityTag: hasNewStream
              ? (qualityTag.isNotEmpty ? qualityTag : (prev?.qualityTag ?? ''))
              : (prev?.qualityTag ?? ''),
          streamSavedAtMs: hasNewStream ? now : (prev?.streamSavedAtMs ?? 0),
        ),
      );
      if (onlineWatchHistory.length > 40) onlineWatchHistory.removeLast();
    }
    unawaited(_persistOnlineWatchHistory());
    if (force) notifyListeners();
  }

  void removeOnlineWatch(String pageUrl) {
    onlineWatchHistory.removeWhere((e) => e.pageUrl == pageUrl);
    unawaited(_persistOnlineWatchHistory());
    notifyListeners();
  }

  void removeOnlineWatchBatch(Set<String> pageUrls) {
    if (pageUrls.isEmpty) return;
    onlineWatchHistory.removeWhere((e) => pageUrls.contains(e.pageUrl));
    unawaited(_persistOnlineWatchHistory());
    notify('Removed ${pageUrls.length} item${pageUrls.length == 1 ? '' : 's'}');
    notifyListeners();
  }

  Future<void> shareOnlineWatchLinks(List<OnlineWatchItem> items) async {
    if (items.isEmpty) return;
    final text = items.length == 1
        ? '${items.first.title}\n${items.first.pageUrl}'
        : items.map((e) => '${e.title}\n${e.pageUrl}').join('\n\n');
    await NativeBridge.shareText(text, subject: items.length == 1 ? items.first.title : 'Aurex Watch Links');
  }

  void clearOnlineWatchHistory() {
    onlineWatchHistory.clear();
    unawaited(_persistOnlineWatchHistory());
    notify('Online watch history cleared');
    notifyListeners();
  }

  void recordOnlineAudioProgress({
    required String pageUrl,
    required String title,
    required double posSec,
    required double durSec,
    String thumbnailUrl = '',
    String streamUrl = '',
    String audioUrl = '',
    String ua = '',
    String referer = '',
    String origin = '',
    String cookie = '',
    bool? isHls,
    bool? isDash,
    String qualityTag = '',
    bool force = false,
  }) {
    _recordOnlineAudio(
      pageUrl: pageUrl,
      title: title,
      posSec: posSec,
      durSec: durSec,
      thumbnailUrl: thumbnailUrl,
      streamUrl: streamUrl,
      audioUrl: audioUrl,
      ua: ua,
      referer: referer,
      origin: origin,
      cookie: cookie,
      isHls: isHls,
      isDash: isDash,
      qualityTag: qualityTag,
      force: force,
    );
  }

  void _recordOnlineAudio({
    required String pageUrl,
    required String title,
    required double posSec,
    required double durSec,
    String thumbnailUrl = '',
    String streamUrl = '',
    String audioUrl = '',
    String ua = '',
    String referer = '',
    String origin = '',
    String cookie = '',
    bool? isHls,
    bool? isDash,
    String qualityTag = '',
    bool force = false,
  }) {
    if (!saveOnlineVideoHistory) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (!force && now - _lastOnlineAudioSaveMs < 3500) return;
    _lastOnlineAudioSaveMs = now;
    final normUrl = pageUrl.split('#').first;
    final resolvedTitle = title.isNotEmpty ? title : hostOfUrl(normUrl);
    final finished = durSec > 0 && posSec >= durSec * 0.96;
    OnlineWatchItem? prev;
    for (final existing in onlineAudioHistory) {
      if (_isSameOnlineWatchItem(existing, normUrl: normUrl, title: resolvedTitle, durSec: durSec)) {
        prev = existing;
        break;
      }
    }
    final resolvedThumb = thumbnailUrl.trim().isNotEmpty
        ? thumbnailUrl.trim()
        : (prev?.thumbnailUrl ?? '');
    final hasNewStream = streamUrl.trim().isNotEmpty;
    onlineAudioHistory.removeWhere(
      (e) => _isSameOnlineWatchItem(e, normUrl: normUrl, title: resolvedTitle, durSec: durSec),
    );
    if (!finished && posSec >= 1.0) {
      onlineAudioHistory.insert(
        0,
        OnlineWatchItem(
          pageUrl: normUrl,
          title: title.isNotEmpty ? title : hostOfUrl(normUrl),
          positionSec: posSec,
          durationSec: durSec,
          updatedAtMs: now,
          thumbnailUrl: resolvedThumb,
          streamUrl: hasNewStream ? streamUrl.trim() : (prev?.streamUrl ?? ''),
          audioUrl: hasNewStream ? audioUrl.trim() : (prev?.audioUrl ?? ''),
          ua: hasNewStream ? ua : (prev?.ua ?? ''),
          referer: hasNewStream
              ? (referer.isNotEmpty ? referer : normUrl)
              : (prev?.referer ?? ''),
          origin: hasNewStream ? origin : (prev?.origin ?? ''),
          cookie: hasNewStream ? cookie : (prev?.cookie ?? ''),
          isHls: hasNewStream ? (isHls ?? false) : (prev?.isHls ?? false),
          isDash: hasNewStream ? (isDash ?? false) : (prev?.isDash ?? false),
          qualityTag: hasNewStream
              ? (qualityTag.isNotEmpty ? qualityTag : (prev?.qualityTag ?? ''))
              : (prev?.qualityTag ?? ''),
          streamSavedAtMs: hasNewStream ? now : (prev?.streamSavedAtMs ?? 0),
        ),
      );
      if (onlineAudioHistory.length > 40) onlineAudioHistory.removeLast();
    }
    unawaited(_persistOnlineAudioHistory());
    if (force) notifyListeners();
  }

  void recordLocalAudioResume(String key, int posMs, int durMs, {bool force = false}) {
    final k = key.trim();
    if (k.isEmpty || durMs <= 10000) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    final finished = posMs >= (durMs * 0.95).round();
    if (posMs < 2000 || finished) {
      final removedA = localAudioResumeMap.remove(k) != null;
      final removedL = localResumeMap.remove(k) != null;
      if (removedA || removedL) {
        unawaited(_persistLocalAudioResumeMap());
        notifyListeners();
      }
      return;
    }
    if (!force && now - _lastLocalAudioSaveMs < 3500) return;
    _lastLocalAudioSaveMs = now;
    final entry = LocalResumeEntry(posMs: posMs, durMs: durMs, ts: now);
    localAudioResumeMap[k] = entry;
    localResumeMap[k] = entry;
    unawaited(_persistLocalAudioResumeMap());
    if (force) notifyListeners();
  }

  void removeOnlineAudio(String pageUrl) {
    onlineAudioHistory.removeWhere((e) => e.pageUrl == pageUrl);
    unawaited(_persistOnlineAudioHistory());
    notifyListeners();
  }

  void removeOnlineAudioBatch(Set<String> pageUrls) {
    if (pageUrls.isEmpty) return;
    onlineAudioHistory.removeWhere((e) => pageUrls.contains(e.pageUrl));
    unawaited(_persistOnlineAudioHistory());
    notify('Removed ${pageUrls.length} item${pageUrls.length == 1 ? '' : 's'}');
    notifyListeners();
  }

  void clearOnlineAudioHistory() {
    onlineAudioHistory.clear();
    unawaited(_persistOnlineAudioHistory());
    notify('Online listening history cleared');
    notifyListeners();
  }

  Future<void> removeLocalContinueListening(String uri) async {
    final keysToClear = <String>{uri};
    for (final a in localAudios) {
      if (a.uri == uri) {
        if (a.filePath.isNotEmpty) keysToClear.add(a.filePath);
        final fnLower = a.fileName.trim().toLowerCase();
        if (fnLower.isNotEmpty) {
          final suffix = '/$fnLower';
          for (final k in [...localResumeMap.keys, ...localAudioResumeMap.keys]) {
            final kl = k.trim().toLowerCase();
            if (kl == fnLower || kl.endsWith(suffix)) keysToClear.add(k);
          }
        }
        break;
      }
    }
    for (final k in keysToClear) {
      localAudioResumeMap.remove(k);
      localResumeMap.remove(k);
      await NativeBridge.clearLocalResume(key: k);
    }
    unawaited(_persistLocalAudioResumeMap());
    notifyListeners();
  }

  Future<void> clearAllLocalContinueListening() async {
    final audioKeys = <String>{...localAudioResumeMap.keys};
    for (final a in localAudios) {
      audioKeys.add(a.uri);
      if (a.filePath.isNotEmpty) audioKeys.add(a.filePath);
    }
    for (final k in audioKeys) {
      localAudioResumeMap.remove(k);
      localResumeMap.remove(k);
      await NativeBridge.clearLocalResume(key: k);
    }
    unawaited(_persistLocalAudioResumeMap());
    notify('Continue listening cleared');
    notifyListeners();
  }

  static String _withResumeTimestamp(String rawUrl, int resumeSec) {
    final clean = rawUrl.split('#').first.trim();
    if (resumeSec < 3 || !SocialMediaExtractor.isYouTubeVideoUrl(clean)) return clean;
    final uri = Uri.tryParse(clean);
    if (uri == null || uri.path.toLowerCase().contains('/shorts/')) return clean;
    final qp = Map<String, String>.from(uri.queryParameters);
    qp['t'] = '${resumeSec}s';
    return uri.replace(queryParameters: qp).toString();
  }

  void resumeOnlineWatchInBrowser(
    OnlineWatchItem item, {
    bool standalone = false,
    bool preferAudio = false,
  }) {
    final pageUrl = item.pageUrl.trim();
    if (pageUrl.isEmpty) return;
    final resumeSec = _smartResumePosMs(item.positionSec, item.durationSec) ~/ 1000;
    final targetUrl = _withResumeTimestamp(pageUrl, resumeSec);
    if (standalone) {
      NativeBridge.openUrlInBrowserWindow(targetUrl);
      return;
    }
    // 0ms instant resume if this media is already open in any non-incognito tab.
    final openTab = _findOpenTabForPage(pageUrl);
    if (openTab != null) {
      final idx = tabs.indexWhere((t) => t.id == openTab.id);
      if (idx >= 0) {
        selectTab(idx);
        final wv = webControllers[openTab.id];
        if (wv != null) {
          if (resumeSec >= 3 && (openTab.mediaState.currentTimeSec - resumeSec).abs() > 3.0) {
            unawaited(wv.mediaControl('seekTo', value: resumeSec.toDouble()));
          }
          unawaited(wv.mediaControl('play'));
        }
        return;
      }
    }
    final tab = openNewTab(url: targetUrl, incognito: false, select: true);
    final wantKey = BrowserController._canonicalHistoryKey(pageUrl);
    final selector = preferAudio ? 'audio,video' : 'video,audio';
    final nudgeJs = '(function(){try{'
        'var vs=document.querySelectorAll("$selector");'
        'var v=null;for(var i=0;i<vs.length;i++){if(vs[i].readyState>=1||vs[i].src||vs[i].currentSrc){v=vs[i];break;}}'
        'if(!v)return;'
        'var want=$resumeSec;'
        'if(want>=3&&isFinite(v.duration)&&v.duration>want+2&&Math.abs((v.currentTime||0)-want)>4){try{v.currentTime=want;}catch(_){}}'
        'if(v.paused){try{v.muted=false;}catch(_){}var p=v.play();if(p&&p.catch){p.catch(function(){try{v.muted=true;v.play();}catch(_){}});}}'
        '}catch(_){}})();';
    for (final delayMs in const [1100, 2200, 3400]) {
      Future<void>.delayed(Duration(milliseconds: delayMs), () {
        final wv = webControllers[tab.id];
        if (wv == null) return;
        if (BrowserController._canonicalHistoryKey(tab.url) != wantKey) return;
        unawaited(wv.evaluateJs(nudgeJs));
      });
    }
  }

  void resumeOnlineAudioInBrowser(OnlineWatchItem item, {bool standalone = false}) {
    final pageUrl = item.pageUrl.trim();
    if (pageUrl.isEmpty) return;
    final resumeSec = _smartResumePosMs(item.positionSec, item.durationSec) ~/ 1000;
    final targetUrl = _withResumeTimestamp(pageUrl, resumeSec);
    if (standalone) {
      NativeBridge.openUrlInBrowserWindow(targetUrl);
      return;
    }
    final openTab = _findOpenTabForPage(pageUrl);
    if (openTab != null) {
      final idx = tabs.indexWhere((t) => t.id == openTab.id);
      if (idx >= 0) {
        selectTab(idx);
        final wv = webControllers[openTab.id];
        if (wv != null) {
          if (resumeSec >= 3 && (openTab.mediaState.currentTimeSec - resumeSec).abs() > 3.0) {
            unawaited(wv.mediaControl('seekTo', value: resumeSec.toDouble()));
          }
          unawaited(wv.mediaControl('play'));
        }
        return;
      }
    }
    resumeOnlineWatchInBrowser(item, standalone: standalone, preferAudio: true);
  }

  Future<bool> streamOnlineAudioInPlayer(OnlineWatchItem item, {bool standalone = false}) async {
    final pageUrl = item.pageUrl.trim();
    if (pageUrl.isEmpty) return false;
    final openTab = _findOpenTabForPage(pageUrl);
    if (!standalone && openTab != null) {
      final wv = webControllers[openTab.id];
      if (wv != null && (openTab.mediaState.hasActiveMedia || openTab.mediaState.durationSec >= 3.0)) {
        if (item.positionSec >= 3.0 && (openTab.mediaState.currentTimeSec - item.positionSec).abs() > 3.0) {
          unawaited(wv.mediaControl('seekTo', value: item.positionSec));
        }
        unawaited(wv.mediaControl('play'));
        openConnectedWebAudioPlayer(openTab);
        return true;
      }
    }
    // YouTube / YouTube Music audio URLs are PO-token/SABR gated outside WebView —
    // resume directly in WebView at the exact timestamp instead of stalling or hitting 403.
    if (SocialMediaExtractor.isYouTubeVideoUrl(pageUrl)) {
      resumeOnlineAudioInBrowser(item, standalone: standalone);
      return false;
    }
    Timer? slowToastTimer;
    try {
      await SiteQualityPrefs.load();
      final smartStartMs = _smartResumePosMs(item.positionSec, item.durationSec);

      // Tier 0 (0ms): Live open-tab captured audio stream
      final liveAudio = openTab != null ? _bestLiveAudioStreamForTab(openTab) : null;
      if (liveAudio != null) {
        updateOnlineAudioStreamSnapshot(
          pageUrl: pageUrl,
          streamUrl: liveAudio.streamUrl,
          audioUrl: liveAudio.audioUrl,
          ua: liveAudio.ua,
          referer: liveAudio.referer,
          origin: liveAudio.origin,
          cookie: liveAudio.cookie,
          isHls: liveAudio.isHls,
          isDash: liveAudio.isDash,
          qualityTag: liveAudio.qualityTag,
          thumbnailUrl: item.thumbnailUrl,
        );
        await openAudioInAurexPlayer(
          url: liveAudio.streamUrl,
          title: item.title.isNotEmpty ? item.title : hostOfUrl(pageUrl),
          artist: hostOfUrl(pageUrl).replaceFirst('www.', ''),
          ua: liveAudio.ua,
          referer: liveAudio.referer,
          origin: liveAudio.origin,
          cookie: liveAudio.cookie,
          isHls: liveAudio.isHls,
          isDash: liveAudio.isDash,
          thumbnailUrl: item.thumbnailUrl,
          pageUrl: pageUrl,
          startPosMs: smartStartMs,
        );
        return true;
      }

      // Tier 1 (0ms): In-memory extractor cache
      final cached = SocialMediaExtractor.peekCached(pageUrl);
      ExtractedPageMedia? extracted = (cached != null && cached.choices.isNotEmpty) ? cached : null;

      // Tier 2 (0ms): Fresh persisted stream snapshot
      if (extracted == null && item.isStreamSnapshotFresh()) {
        final streamUrl = item.audioUrl.isNotEmpty ? item.audioUrl : item.streamUrl;
        unawaited(extractOnlineWatchStream(pageUrl));
        await openAudioInAurexPlayer(
          url: streamUrl,
          title: item.title.isNotEmpty ? item.title : hostOfUrl(pageUrl),
          artist: hostOfUrl(pageUrl).replaceFirst('www.', ''),
          ua: item.ua,
          referer: item.referer.isNotEmpty ? item.referer : pageUrl,
          origin: item.origin,
          cookie: item.cookie,
          isHls: item.isHls,
          isDash: item.isDash,
          thumbnailUrl: item.thumbnailUrl,
          pageUrl: pageUrl,
          startPosMs: smartStartMs,
        );
        return true;
      }

      // Tier 3: Fast deduplicated extraction (2.5s cap) before falling back to WebView
      if (extracted == null) {
        slowToastTimer = Timer(const Duration(milliseconds: 450), () {
          notify('Resuming audio…');
        });
        extracted = await _extractForPageDeduped(pageUrl)
            .timeout(const Duration(milliseconds: 2500), onTimeout: () => const ExtractedPageMedia());
        slowToastTimer.cancel();
      }
      if (extracted.choices.isNotEmpty) {
        final freshThumb = extracted.thumbnailUrl.trim();
        final resolvedThumb = freshThumb.isNotEmpty ? freshThumb : item.thumbnailUrl;
        final audioChoices = extracted.choices.where((c) => c.isAudioOnly).toList();
        final picked = audioChoices.isNotEmpty
            ? audioChoices.first
            : _pickBestPlayableChoice(extracted.choices, pageUrl);
        final streamUrl = picked.audioUrl.isNotEmpty ? picked.audioUrl : picked.url;
        updateOnlineAudioStreamSnapshot(
          pageUrl: pageUrl,
          streamUrl: streamUrl,
          audioUrl: picked.audioUrl,
          ua: picked.ua,
          referer: picked.referer.isNotEmpty ? picked.referer : pageUrl,
          origin: picked.origin,
          cookie: picked.cookie,
          isHls: picked.isHls,
          isDash: picked.isDash,
          qualityTag: picked.label,
          thumbnailUrl: resolvedThumb,
        );
        final effTitle = item.title.isNotEmpty ? item.title : extracted.title;
        final effDurMs = extracted.durationSec > 0
            ? extracted.durationSec * 1000
            : (item.durationSec * 1000).round();
        final rawPosMs = (item.positionSec * 1000).round();
        final resolvedStartMs = (effDurMs > 0 && rawPosMs >= (effDurMs * 0.96).round()) ? 0 : rawPosMs;
        await openAudioInAurexPlayer(
          url: streamUrl,
          title: effTitle,
          artist: hostOfUrl(pageUrl).replaceFirst('www.', ''),
          ua: picked.ua,
          referer: picked.referer.isNotEmpty ? picked.referer : pageUrl,
          origin: picked.origin,
          cookie: picked.cookie,
          isHls: picked.isHls,
          isDash: picked.isDash,
          thumbnailUrl: resolvedThumb,
          pageUrl: pageUrl,
          startPosMs: resolvedStartMs,
        );
        return true;
      }
    } catch (_) {
    } finally {
      slowToastTimer?.cancel();
    }
    resumeOnlineAudioInBrowser(item, standalone: standalone);
    return false;
  }

  /// Automatically recovers a failed or expired online audio stream by re-extracting a fresh URL
  /// and restarting playback at the current/saved position without dropping the user out of the player.
  Future<bool> recoverFailedOnlineAudio(String failedUri, {bool manual = false}) async {
    final meta = _nativeAudioMetaByUri[failedUri];
    final pageUrl = meta?.pageUrl.trim() ?? '';
    if (!pageUrl.startsWith('http://') && !pageUrl.startsWith('https://')) return false;
    final norm = pageUrl.split('#').first.trim();
    if (_audioRecoveryInFlight.contains(norm)) return false;
    final now = DateTime.now().millisecondsSinceEpoch;
    final lastAttempt = _audioRecoveryAttemptMs[norm] ?? 0;
    if (!manual && now - lastAttempt < 15000) return false;
    _audioRecoveryInFlight.add(norm);
    _audioRecoveryAttemptMs[norm] = now;
    try {
      await SiteQualityPrefs.load();
      final extracted = await extractOnlineWatchStream(pageUrl, forceRefresh: true)
          .timeout(const Duration(seconds: 8), onTimeout: () => const ExtractedPageMedia());
      if (extracted.choices.isEmpty) return false;
      final audioChoices = extracted.choices.where((c) => c.isAudioOnly).toList();
      final picked = audioChoices.isNotEmpty
          ? audioChoices.first
          : _pickBestPlayableChoice(extracted.choices, pageUrl);
      final streamUrl = picked.audioUrl.isNotEmpty ? picked.audioUrl : picked.url;
      if (streamUrl.trim().isEmpty) return false;
      final st = audioStateNotifier.value;
      OnlineWatchItem? hist;
      for (final e in onlineAudioHistory) {
        if (e.pageUrl == norm) {
          hist = e;
          break;
        }
      }
      final resolvedThumb = extracted.thumbnailUrl.trim().isNotEmpty
          ? extracted.thumbnailUrl.trim()
          : (meta?.thumbnailUrl.isNotEmpty == true ? meta!.thumbnailUrl : (hist?.thumbnailUrl ?? ''));
      final effTitle = st.title.isNotEmpty
          ? st.title
          : (hist?.title.isNotEmpty == true ? hist!.title : extracted.title);
      final resumeMs = st.positionMs > 0
          ? st.positionMs
          : (hist != null ? _smartResumePosMs(hist.positionSec, hist.durationSec) : 0);
      updateOnlineAudioStreamSnapshot(
        pageUrl: pageUrl,
        streamUrl: streamUrl,
        audioUrl: picked.audioUrl,
        ua: picked.ua,
        referer: picked.referer.isNotEmpty ? picked.referer : pageUrl,
        origin: picked.origin,
        cookie: picked.cookie,
        isHls: picked.isHls,
        isDash: picked.isDash,
        qualityTag: picked.label,
        thumbnailUrl: resolvedThumb,
      );
      await openAudioInAurexPlayer(
        url: streamUrl,
        title: effTitle,
        artist: hostOfUrl(pageUrl).replaceFirst('www.', ''),
        ua: picked.ua,
        referer: picked.referer.isNotEmpty ? picked.referer : pageUrl,
        origin: picked.origin,
        cookie: picked.cookie,
        isHls: picked.isHls,
        isDash: picked.isDash,
        thumbnailUrl: resolvedThumb,
        pageUrl: pageUrl,
        startPosMs: resumeMs,
      );
      return true;
    } catch (_) {
      return false;
    } finally {
      _audioRecoveryInFlight.remove(norm);
    }
  }

  Future<void> playLocalAudio(LocalMediaItem item, {List<LocalMediaItem>? queueSource}) async {
    webAudioPlayerTabId = null;
    final source = (queueSource != null && queueSource.isNotEmpty)
        ? queueSource
        : () {
            final sameFolder = localAudios.where((a) => a.folder == item.folder).toList();
            return sameFolder.length > 1 ? sameFolder : [item];
          }();
    var startIdx = source.indexWhere((a) => a.uri == item.uri);
    if (startIdx < 0) startIdx = 0;
    final res = resumeForLocalMedia(item);
    final rawPos = res?.posMs ?? 0;
    final dur = item.durationMs > 0 ? item.durationMs : (res?.durMs ?? 0);
    final smartStart = (dur > 0 && rawPos >= (dur * 0.95).round()) ? 0 : rawPos;
    final tracks = source
        .map((a) => AudioTrackItem(
              uri: a.uri,
              title: a.title,
              artist: a.artist.isNotEmpty ? a.artist : a.folder,
            ))
        .toList();
    await playAudioQueue(tracks, startIndex: startIdx, startPositionMs: smartStart);
  }


  /// Deduplicates concurrent `SocialMediaExtractor.extractRichForPage` calls for the same page
  /// so background prewarm, pointer-down prewarm, tap-to-play, and VideoPlayerScreen share
  /// a single in-flight extraction.
  Future<ExtractedPageMedia> extractOnlineWatchStream(
    String pageUrl, {
    bool forceRefresh = false,
  }) {
    final norm = pageUrl.split('#').first.trim();
    if (!forceRefresh) {
      final inflight = _inFlightExtractions[norm];
      if (inflight != null) return inflight;
    }
    final openTab = _findOpenTabForPage(pageUrl);
    final sniffed = openTab != null
        ? <DetectedStream>[...openTab.ytCapturedStreams, ...openTab.detectedStreams]
        : const <DetectedStream>[];
    final fut = SocialMediaExtractor.extractRichForPage(
      pageUrl,
      webController: openTab != null ? webControllers[openTab.id] : null,
      sniffedStreams: sniffed,
      forceRefresh: forceRefresh,
    ).timeout(
      const Duration(seconds: 10),
      onTimeout: () => const ExtractedPageMedia(),
    ).whenComplete(() {
      _inFlightExtractions.remove(norm);
    });
    _inFlightExtractions[norm] = fut;
    return fut;
  }

  Future<ExtractedPageMedia> _extractForPageDeduped(
    String pageUrl, {
    bool forceRefresh = false,
  }) =>
      extractOnlineWatchStream(pageUrl, forceRefresh: forceRefresh);

  BrowserTab? _findOpenTabForPage(String pageUrl) {
    final target = BrowserController._canonicalHistoryKey(pageUrl);
    if (target.isEmpty) return null;
    for (final t in tabs) {
      if (t.incognito) continue;
      if (BrowserController._canonicalHistoryKey(t.url) == target) return t;
    }
    return null;
  }

  ({
    String streamUrl,
    String audioUrl,
    String ua,
    String referer,
    String origin,
    String cookie,
    bool isHls,
    bool isDash,
    String qualityTag,
  })? _bestLiveStreamForTab(BrowserTab tab) {
    final pageUrl = tab.url.trim();
    if (!pageUrl.startsWith('http')) return null;
    final cached = SocialMediaExtractor.peekCached(pageUrl);
    if (cached != null && cached.choices.isNotEmpty) {
      final best = _pickBestPlayableChoice(cached.choices, pageUrl);
      if (!best.isAudioOnly && !isAudioStreamUrl(best.url) && best.url.startsWith('http')) {
        return (
          streamUrl: best.url,
          audioUrl: best.audioUrl,
          ua: best.ua,
          referer: best.referer.isNotEmpty ? best.referer : pageUrl,
          origin: best.origin,
          cookie: best.cookie,
          isHls: best.isHls,
          isDash: best.isDash,
          qualityTag: best.label,
        );
      }
    }
    for (final s in tab.detectedStreams) {
      if (!s.url.startsWith('http')) continue;
      if (isAudioStreamUrl(s.url, kind: s.kind)) continue;
      final kindUp = s.kind.toUpperCase();
      return (
        streamUrl: s.url,
        audioUrl: s.audioUrl,
        ua: s.ua,
        referer: s.referer.isNotEmpty ? s.referer : pageUrl,
        origin: s.origin,
        cookie: s.cookie,
        isHls: kindUp == 'HLS' || s.url.toLowerCase().contains('.m3u8'),
        isDash: kindUp == 'DASH' || s.url.toLowerCase().contains('.mpd'),
        qualityTag: s.kind,
      );
    }
    if (tab.ytCapturedStreams.isNotEmpty) {
      DetectedStream? vid;
      DetectedStream? aud;
      for (final s in tab.ytCapturedStreams) {
        if (!s.url.startsWith('http')) continue;
        if (s.kind == 'YT_VID' && vid == null) vid = s;
        if (s.kind == 'YT_AUD' && aud == null) aud = s;
      }
      if (vid != null) {
        return (
          streamUrl: vid.url,
          audioUrl: aud?.url ?? '',
          ua: vid.ua,
          referer: vid.referer.isNotEmpty ? vid.referer : pageUrl,
          origin: vid.origin,
          cookie: vid.cookie,
          isHls: false,
          isDash: false,
          qualityTag: 'YT',
        );
      }
    }
    return null;
  }

  ({
    String streamUrl,
    String audioUrl,
    String ua,
    String referer,
    String origin,
    String cookie,
    bool isHls,
    bool isDash,
    String qualityTag,
  })? _bestLiveAudioStreamForTab(BrowserTab tab) {
    final pageUrl = tab.url.trim();
    if (!pageUrl.startsWith('http')) return null;
    final cached = SocialMediaExtractor.peekCached(pageUrl);
    if (cached != null && cached.choices.isNotEmpty) {
      final audioChoices = cached.choices.where((c) => c.isAudioOnly).toList();
      final best = audioChoices.isNotEmpty
          ? audioChoices.first
          : _pickBestPlayableChoice(cached.choices, pageUrl);
      final u = best.audioUrl.isNotEmpty ? best.audioUrl : best.url;
      if (u.startsWith('http')) {
        return (
          streamUrl: u,
          audioUrl: best.audioUrl,
          ua: best.ua,
          referer: best.referer.isNotEmpty ? best.referer : pageUrl,
          origin: best.origin,
          cookie: best.cookie,
          isHls: best.isHls,
          isDash: best.isDash,
          qualityTag: best.label,
        );
      }
    }
    for (final s in tab.ytCapturedStreams) {
      if (s.kind == 'YT_AUD' && s.url.startsWith('http')) {
        return (
          streamUrl: s.url,
          audioUrl: s.url,
          ua: s.ua,
          referer: s.referer.isNotEmpty ? s.referer : pageUrl,
          origin: s.origin,
          cookie: s.cookie,
          isHls: false,
          isDash: false,
          qualityTag: 'YT Audio',
        );
      }
    }
    for (final s in tab.detectedStreams) {
      if (!s.url.startsWith('http')) continue;
      if (!isAudioStreamUrl(s.url, kind: s.kind) && tab.mediaState.hasVideo) continue;
      final kindUp = s.kind.toUpperCase();
      final lowUrl = s.url.toLowerCase();
      return (
        streamUrl: s.url,
        audioUrl: s.audioUrl,
        ua: s.ua,
        referer: s.referer.isNotEmpty ? s.referer : pageUrl,
        origin: s.origin,
        cookie: s.cookie,
        isHls: kindUp == 'HLS' || lowUrl.contains('.m3u8'),
        isDash: kindUp == 'DASH' || lowUrl.contains('.mpd'),
        qualityTag: s.kind,
      );
    }
    return null;
  }

  void _backfillWatchSnapshotFromTab(BrowserTab tab) {
    if (tab.incognito || !saveOnlineVideoHistory || !tab.url.startsWith('http')) return;
    final normUrl = tab.url.split('#').first.trim();
    if (normUrl.isEmpty) return;
    if (onlineWatchHistory.any((e) => e.pageUrl == normUrl)) {
      final live = _bestLiveStreamForTab(tab);
      if (live != null) {
        updateOnlineWatchStreamSnapshot(
          pageUrl: normUrl,
          streamUrl: live.streamUrl,
          audioUrl: live.audioUrl,
          ua: live.ua,
          referer: live.referer,
          origin: live.origin,
          cookie: live.cookie,
          isHls: live.isHls,
          isDash: live.isDash,
          qualityTag: live.qualityTag,
        );
      }
    }
    if (onlineAudioHistory.any((e) => e.pageUrl == normUrl)) {
      final liveAudio = _bestLiveAudioStreamForTab(tab);
      if (liveAudio != null) {
        updateOnlineAudioStreamSnapshot(
          pageUrl: normUrl,
          streamUrl: liveAudio.streamUrl,
          audioUrl: liveAudio.audioUrl,
          ua: liveAudio.ua,
          referer: liveAudio.referer,
          origin: liveAudio.origin,
          cookie: liveAudio.cookie,
          isHls: liveAudio.isHls,
          isDash: liveAudio.isDash,
          qualityTag: liveAudio.qualityTag,
        );
      }
    }
  }

  /// Persists a verified stream snapshot onto a matching `onlineWatchHistory` entry so the
  /// next tap from Continue Watching starts playing immediately without waiting for re-extraction.
  void updateOnlineWatchStreamSnapshot({
    required String pageUrl,
    required String streamUrl,
    String audioUrl = '',
    String ua = '',
    String referer = '',
    String origin = '',
    String cookie = '',
    bool isHls = false,
    bool isDash = false,
    String qualityTag = '',
    String thumbnailUrl = '',
  }) {
    final normUrl = pageUrl.split('#').first.trim();
    if (normUrl.isEmpty || streamUrl.trim().isEmpty) return;
    final canonKey = canonicalWatchUrlKey(normUrl);
    final idx = onlineWatchHistory.indexWhere(
      (e) => e.pageUrl == normUrl || (canonKey.isNotEmpty && canonicalWatchUrlKey(e.pageUrl) == canonKey),
    );
    if (idx < 0) return;
    final old = onlineWatchHistory[idx];
    onlineWatchHistory[idx] = old.copyWith(
      thumbnailUrl: thumbnailUrl.trim().isNotEmpty ? thumbnailUrl.trim() : null,
      streamUrl: streamUrl.trim(),
      audioUrl: audioUrl.trim(),
      ua: ua,
      referer: referer.isNotEmpty ? referer : normUrl,
      origin: origin,
      cookie: cookie,
      isHls: isHls,
      isDash: isDash,
      qualityTag: qualityTag,
      streamSavedAtMs: DateTime.now().millisecondsSinceEpoch,
    );
    unawaited(_persistOnlineWatchHistory());
  }

  /// Persists a verified stream snapshot onto a matching `onlineAudioHistory` entry.
  void updateOnlineAudioStreamSnapshot({
    required String pageUrl,
    required String streamUrl,
    String audioUrl = '',
    String ua = '',
    String referer = '',
    String origin = '',
    String cookie = '',
    bool isHls = false,
    bool isDash = false,
    String qualityTag = '',
    String thumbnailUrl = '',
  }) {
    final normUrl = pageUrl.split('#').first.trim();
    if (normUrl.isEmpty || streamUrl.trim().isEmpty) return;
    final idx = onlineAudioHistory.indexWhere((e) => e.pageUrl == normUrl);
    if (idx < 0) return;
    final old = onlineAudioHistory[idx];
    onlineAudioHistory[idx] = old.copyWith(
      thumbnailUrl: thumbnailUrl.trim().isNotEmpty ? thumbnailUrl.trim() : null,
      streamUrl: streamUrl.trim(),
      audioUrl: audioUrl.trim(),
      ua: ua,
      referer: referer.isNotEmpty ? referer : normUrl,
      origin: origin,
      cookie: cookie,
      isHls: isHls,
      isDash: isDash,
      qualityTag: qualityTag,
      streamSavedAtMs: DateTime.now().millisecondsSinceEpoch,
    );
    unawaited(_persistOnlineAudioHistory());
  }

  int _smartResumePosMs(double posSec, double durSec) {
    final effDurMs = (durSec * 1000).round();
    final rawPosMs = (posSec * 1000).round();
    if (rawPosMs < 0) return 0;
    return (effDurMs > 0 && rawPosMs >= (effDurMs * 0.96).round()) ? 0 : rawPosMs;
  }

  /// Pre-warms native Media3 ExoPlayer buffers for the top Continue Watching online videos
  /// when Media Hub opens or resumes, skipping on slow/data-saver networks and capping to 1 on low-RAM tiers.
  /// Preloads Continue Watching thumbnails (RAM + 7-day disk cache) & favicons
  /// so Aurex Player renders cards on Frame 0 with zero pop-in or jump.
  Future<void> prewarmContinueWatchingThumbnails({int maxOnline = 8, int maxLocal = 6}) async {
    final urls = <String>[];
    for (final o in onlineWatchHistory.take(maxOnline)) {
      urls.add(o.pageUrl);
      var thumb = o.thumbnailUrl.trim();
      if (!thumb.startsWith('http://') && !thumb.startsWith('https://')) {
        final ytId = MediaToolsEngine.ytThumbIdOf(o.pageUrl);
        if (ytId != null && ytId.isNotEmpty) {
          final cands = MediaToolsEngine.ytThumbCandidates(ytId);
          if (cands.isNotEmpty) thumb = cands.last;
        }
      }
      if (thumb.startsWith('http://') || thumb.startsWith('https://')) {
        unawaited(AurexImageCache.instance.fetch(thumb, referer: o.pageUrl));
      }
    }
    for (final a in onlineAudioHistory.take(6)) {
      urls.add(a.pageUrl);
    }
    if (urls.isNotEmpty) {
      unawaited(FaviconEngine.instance.prewarmHosts(urls));
    }
    final localKeys = localResumeMap.keys.take(maxLocal).toList();
    for (final uri in localKeys) {
      if (NativeBridge.getCachedMediaThumbSync(uri, isVideo: true) == null) {
        unawaited(NativeBridge.getMediaThumb(uri, isVideo: true));
      }
    }
  }

  Future<void> prewarmContinueWatching({int maxItems = 2}) async {
    unawaited(prewarmContinueWatchingThumbnails());
    if (onlineWatchHistory.isEmpty && onlineAudioHistory.isEmpty) return;
    if (await NetworkAdvisor.isSlowOrDataSaver()) return;
    final cap = AurexPerfTier.instance.low ? 1 : maxItems.clamp(1, 2);
    await SiteQualityPrefs.load();
    for (final item in onlineWatchHistory.take(cap).toList()) {
      if (pendingVideoPlayer != null) return; // User already launched a video.
      await _prewarmSingleOnlineWatchItem(item, allowNetworkExtract: true);
    }
    for (final item in onlineAudioHistory.take(cap).toList()) {
      if (pendingOpenAudioPlayer) return;
      await _prewarmSingleOnlineAudioItem(item, allowNetworkExtract: true);
    }
  }

  /// Eager single-item pre-warm triggered on `onPointerDown`/`onTapDown` of a Continue Watching card/row
  /// so TLS, manifest, and first video frame begin preparing ~80–150ms before tap-up completes.
  void prewarmOnlineWatchItem(OnlineWatchItem item) {
    final pageUrl = item.pageUrl.trim();
    if (pageUrl.isEmpty) return;
    unawaited(_prewarmSingleOnlineWatchItem(item, allowNetworkExtract: true));
  }

  /// Eager single-item pre-warm triggered on `onPointerDown`/`onTapDown` of a Continue Listening card/row
  /// so stream extraction and snapshot refresh are ready before tap-up completes.
  void prewarmOnlineAudioItem(OnlineWatchItem item) {
    final pageUrl = item.pageUrl.trim();
    if (pageUrl.isEmpty) return;
    unawaited(_prewarmSingleOnlineAudioItem(item, allowNetworkExtract: true));
  }

  Future<void> _prewarmSingleOnlineAudioItem(
    OnlineWatchItem item, {
    required bool allowNetworkExtract,
  }) async {
    final pageUrl = item.pageUrl.trim();
    if (pageUrl.isEmpty || SocialMediaExtractor.isYouTubeVideoUrl(pageUrl)) return;
    try {
      final openTab = _findOpenTabForPage(pageUrl);
      final live = openTab != null ? _bestLiveAudioStreamForTab(openTab) : null;
      if (live != null) {
        updateOnlineAudioStreamSnapshot(
          pageUrl: pageUrl,
          streamUrl: live.streamUrl,
          audioUrl: live.audioUrl,
          ua: live.ua,
          referer: live.referer,
          origin: live.origin,
          cookie: live.cookie,
          isHls: live.isHls,
          isDash: live.isDash,
          qualityTag: live.qualityTag,
        );
        return;
      }
      final cached = SocialMediaExtractor.peekCached(pageUrl);
      if (cached != null && cached.choices.isNotEmpty) return;
      if (item.isStreamSnapshotFresh()) return;
      if (!allowNetworkExtract) return;
      if (await NetworkAdvisor.isSlowOrDataSaver()) return;
      final extracted = await _extractForPageDeduped(pageUrl);
      if (extracted.choices.isEmpty) return;
      final audioChoices = extracted.choices.where((c) => c.isAudioOnly).toList();
      final picked = audioChoices.isNotEmpty
          ? audioChoices.first
          : _pickBestPlayableChoice(extracted.choices, pageUrl);
      final streamUrl = picked.audioUrl.isNotEmpty ? picked.audioUrl : picked.url;
      if (streamUrl.isEmpty) return;
      updateOnlineAudioStreamSnapshot(
        pageUrl: pageUrl,
        streamUrl: streamUrl,
        audioUrl: picked.audioUrl,
        ua: picked.ua,
        referer: picked.referer.isNotEmpty ? picked.referer : pageUrl,
        origin: picked.origin,
        cookie: picked.cookie,
        isHls: picked.isHls,
        isDash: picked.isDash,
        qualityTag: picked.label,
        thumbnailUrl: extracted.thumbnailUrl,
      );
    } catch (_) {}
  }

  Future<void> _prewarmSingleOnlineWatchItem(
    OnlineWatchItem item, {
    required bool allowNetworkExtract,
  }) async {
    final pageUrl = item.pageUrl.trim();
    if (pageUrl.isEmpty || SocialMediaExtractor.isYouTubeVideoUrl(pageUrl)) return;
    try {
      final smartStartMs = _smartResumePosMs(item.positionSec, item.durationSec);
      // 0) Live open tab stream (0ms)
      final openTab = _findOpenTabForPage(pageUrl);
      final live = openTab != null ? _bestLiveStreamForTab(openTab) : null;
      if (live != null) {
        updateOnlineWatchStreamSnapshot(
          pageUrl: pageUrl,
          streamUrl: live.streamUrl,
          audioUrl: live.audioUrl,
          ua: live.ua,
          referer: live.referer,
          origin: live.origin,
          cookie: live.cookie,
          isHls: live.isHls,
          isDash: live.isDash,
          qualityTag: live.qualityTag,
        );
        await NativeBridge.prewarmPlayer(
          url: live.streamUrl,
          audioUrl: live.audioUrl,
          ua: live.ua,
          referer: live.referer,
          origin: live.origin,
          cookie: live.cookie,
          isHls: live.isHls,
          isDash: live.isDash,
          startPosMs: smartStartMs,
        );
        return;
      }
      // 1) In-memory extractor cache (0ms)
      final cached = SocialMediaExtractor.peekCached(pageUrl);
      if (cached != null && cached.choices.isNotEmpty) {
        final best = _pickBestPlayableChoice(cached.choices, pageUrl);
        if (!best.isAudioOnly && !isAudioStreamUrl(best.url)) {
          await NativeBridge.prewarmPlayer(
            url: best.url,
            audioUrl: best.audioUrl,
            ua: best.ua,
            referer: best.referer.isNotEmpty ? best.referer : pageUrl,
            origin: best.origin,
            cookie: best.cookie,
            isHls: best.isHls,
            isDash: best.isDash,
            startPosMs: smartStartMs,
          );
          return;
        }
      }
      // 2) Fresh persisted stream snapshot (0ms)
      if (item.isStreamSnapshotFresh() && !isAudioStreamUrl(item.streamUrl)) {
        await NativeBridge.prewarmPlayer(
          url: item.streamUrl,
          audioUrl: item.audioUrl,
          ua: item.ua,
          referer: item.referer.isNotEmpty ? item.referer : pageUrl,
          origin: item.origin,
          cookie: item.cookie,
          isHls: item.isHls,
          isDash: item.isDash,
          startPosMs: smartStartMs,
        );
        return;
      }
      if (!allowNetworkExtract) return;
      if (await NetworkAdvisor.isSlowOrDataSaver()) return;
      // 3) Deduplicated background extraction — if user taps mid-flight, tap joins this exact Future.
      final extracted = await _extractForPageDeduped(pageUrl);
      if (extracted.choices.isEmpty || pendingVideoPlayer != null) return;
      final best = _pickBestPlayableChoice(extracted.choices, pageUrl);
      if (best.isAudioOnly || isAudioStreamUrl(best.url)) return;
      updateOnlineWatchStreamSnapshot(
        pageUrl: pageUrl,
        streamUrl: best.url,
        audioUrl: best.audioUrl,
        ua: best.ua,
        referer: best.referer.isNotEmpty ? best.referer : pageUrl,
        origin: best.origin,
        cookie: best.cookie,
        isHls: best.isHls,
        isDash: best.isDash,
        qualityTag: best.label,
        thumbnailUrl: extracted.thumbnailUrl,
      );
      await NativeBridge.prewarmPlayer(
        url: best.url,
        audioUrl: best.audioUrl,
        ua: best.ua,
        referer: best.referer.isNotEmpty ? best.referer : pageUrl,
        origin: best.origin,
        cookie: best.cookie,
        isHls: best.isHls,
        isDash: best.isDash,
        startPosMs: smartStartMs,
      );
    } catch (_) {}
  }

  /// Handles a fullscreen video handoff from an Installed Shortcut App into the real unified
  /// Aurex Video Player (Media3 + Liquid Glass HUD) at the exact saved position.
  Future<void> handleWebAppPlayRequest(Map<String, dynamic> req) async {
    final pageUrl = ((req['url'] as String?) ?? '').trim();
    final streamUrl = ((req['streamUrl'] as String?) ?? '').trim();
    if (pageUrl.isEmpty && streamUrl.isEmpty) return;
    final title = ((req['title'] as String?) ?? '').trim();
    final posMs = (req['posMs'] as num?)?.toInt() ?? 0;
    final durMs = (req['durMs'] as num?)?.toInt() ?? 0;
    final poster = ((req['poster'] as String?) ?? '').trim();
    final referer = ((req['referer'] as String?) ?? '').trim();
    final ua = ((req['ua'] as String?) ?? '').trim();
    final cookie = ((req['cookie'] as String?) ?? '').trim();
    final isHls = req['isHls'] == true;
    final isDash = req['isDash'] == true;
    final subsJson = ((req['subtitlesJson'] as String?) ?? '').trim();
    final parsedSubs = <MediaTrackOption>[];
    if (subsJson.isNotEmpty) {
      try {
        final decoded = jsonDecode(subsJson);
        if (decoded is List) {
          final seenSubUrls = <String>{};
          for (int i = 0; i < decoded.length; i++) {
            final item = decoded[i];
            if (item is Map) {
              final u = (item['url']?.toString() ?? '').trim();
              if (u.startsWith('http') && seenSubUrls.add(u)) {
                final rawLabel = (item['label']?.toString() ?? '').trim();
                final lang = (item['lang']?.toString() ?? '').trim();
                final label = rawLabel.isNotEmpty
                    ? rawLabel
                    : (lang.isNotEmpty
                        ? SubtitleEngine.languageName(lang)
                        : SubtitleEngine.labelFromUrl(u, i));
                parsedSubs.add(MediaTrackOption(label: label, language: lang, url: u));
              }
            }
          }
        }
      } catch (_) {}
    }
    returnToWebAppOnPlayerClose = req['returnToWebApp'] == true;
    final effectivePageUrl = pageUrl.isNotEmpty ? pageUrl : streamUrl;
    final normUrl = effectivePageUrl.split('#').first;

    // Direct stream fast-path: if the Shortcut App WebView captured the live HLS/DASH/MP4
    // stream URL (from custom HTML5 players, movie embeds, etc.) and it's not a YouTube watch
    // page (which needs multi-quality + multi-audio + captions from YouTubeExtractor), play
    // directly in the real Aurex Video Player with headers, cookies, and scraped subtitles.
    if (streamUrl.startsWith('http') && !SocialMediaExtractor.isYouTubeVideoUrl(normUrl)) {
      final lower = streamUrl.toLowerCase();
      final effHls = isHls || lower.contains('.m3u8') || lower.contains('/hls');
      final effDash = !effHls && (isDash || lower.contains('.mpd'));
      final effReferer = referer.isNotEmpty ? referer : normUrl;
      final effTitle = title.isNotEmpty ? title : hostOfUrl(normUrl);
      String effOrigin = '';
      try {
        final u = Uri.parse(effReferer);
        if (u.hasScheme && u.host.isNotEmpty) effOrigin = '${u.scheme}://${u.host}';
      } catch (_) {}
      updateOnlineWatchStreamSnapshot(
        pageUrl: normUrl,
        streamUrl: streamUrl,
        ua: ua,
        referer: effReferer,
        origin: effOrigin,
        cookie: cookie,
        isHls: effHls,
        isDash: effDash,
        qualityTag: effHls ? 'HLS' : (effDash ? 'DASH' : 'MP4'),
        thumbnailUrl: poster,
      );
      openVideoPlayer(
        VideoPlayerLaunchRequest(
          queue: [
            VideoQueueEntry(
              url: streamUrl,
              pageUrl: normUrl,
              title: effTitle,
              folder: hostOfUrl(normUrl).replaceFirst('www.', ''),
              qualityTag: effHls ? 'HLS' : (effDash ? 'DASH' : 'MP4'),
              posterUrl: poster,
              durationMs: durMs,
              ua: ua,
              referer: effReferer,
              origin: effOrigin,
              cookie: cookie,
              subtitleUrl: parsedSubs.isNotEmpty ? parsedSubs.first.url : '',
              subtitleTracks: parsedSubs,
              startPosMs: posMs,
              isLocal: false,
              isHls: effHls,
              isDash: effDash,
            ),
          ],
          bgPlay: backgroundPlay,
        ),
      );
      return;
    }

    // Reuse any fresh persisted snapshot for this URL so playback starts in 0ms if available
    OnlineWatchItem? existing;
    for (final e in onlineWatchHistory) {
      if (e.pageUrl == normUrl) {
        existing = e;
        break;
      }
    }
    final item = (existing != null)
        ? existing.copyWith(
            title: title.isNotEmpty ? title : existing.title,
            positionSec: posMs > 0 ? posMs / 1000.0 : existing.positionSec,
            durationSec: durMs > 0 ? durMs / 1000.0 : existing.durationSec,
            thumbnailUrl: poster.isNotEmpty ? poster : existing.thumbnailUrl,
          )
        : OnlineWatchItem(
            pageUrl: normUrl,
            title: title.isNotEmpty ? title : hostOfUrl(normUrl),
            positionSec: posMs / 1000.0,
            durationSec: durMs / 1000.0,
            updatedAtMs: DateTime.now().millisecondsSinceEpoch,
            thumbnailUrl: poster,
          );
    final ok = await streamOnlineWatchInPlayer(item, standalone: true);
    if (!ok && returnToWebAppOnPlayerClose) {
      returnToWebAppOnPlayerClose = false;
      unawaited(NativeBridge.returnFromStandalonePlayer());
    }
  }

  /// Launches direct streaming inside Aurex Video Player for an online Continue Watching item
  /// using a 4-tier 0ms path:
  /// (0) live open-tab stream, (1) in-memory extractor cache, (2) fresh persisted stream snapshot,
  /// (3) instant player shell that resolves via parallel extractor + hidden headless WebView.
  Future<bool> streamOnlineWatchInPlayer(OnlineWatchItem item, {bool standalone = false}) async {
    final pageUrl = item.pageUrl.trim();
    if (pageUrl.isEmpty) return false;
    // YouTube enforces BotGuard PO-token / SABR checks on direct ExoPlayer streams
    // (causing HTTP 403 after the first ~1-2 MB). Resume YouTube directly in Aurex's
    // live WebView tab (0ms if already open, or instant ?t=<sec>s autoplay with full
    // ad-blocking & SponsorBlock) for guaranteed instant playback.
    if (SocialMediaExtractor.isYouTubeVideoUrl(pageUrl)) {
      resumeOnlineWatchInBrowser(item, standalone: standalone);
      return false;
    }
    unawaited(SiteQualityPrefs.load());
    final effDurMs = (item.durationSec * 1000).round();
    final smartStartMs = _smartResumePosMs(item.positionSec, item.durationSec);
    final effTitle = item.title.isNotEmpty ? item.title : hostOfUrl(pageUrl);
    final effFolder = hostOfUrl(pageUrl).replaceFirst('www.', '');

    // Tier 0 (0ms): Active/background open tab already has a live playable stream.
    final openTab = _findOpenTabForPage(pageUrl);
    final live = openTab != null ? _bestLiveStreamForTab(openTab) : null;
    if (live != null) {
      updateOnlineWatchStreamSnapshot(
        pageUrl: pageUrl,
        streamUrl: live.streamUrl,
        audioUrl: live.audioUrl,
        ua: live.ua,
        referer: live.referer,
        origin: live.origin,
        cookie: live.cookie,
        isHls: live.isHls,
        isDash: live.isDash,
        qualityTag: live.qualityTag,
      );
      openVideoPlayer(
        VideoPlayerLaunchRequest(
          queue: [
            VideoQueueEntry(
              url: live.streamUrl,
              audioUrl: live.audioUrl,
              pageUrl: pageUrl,
              title: effTitle,
              folder: effFolder,
              qualityTag: live.qualityTag,
              posterUrl: item.thumbnailUrl,
              durationMs: effDurMs,
              ua: live.ua,
              referer: live.referer,
              origin: live.origin,
              cookie: live.cookie,
              startPosMs: smartStartMs,
              isLocal: false,
              isHls: live.isHls,
              isDash: live.isDash,
            ),
          ],
          bgPlay: backgroundPlay,
        ),
      );
      return true;
    }

    // Tier 1 (0ms): In-memory extractor cache.
    final cached = SocialMediaExtractor.peekCached(pageUrl);
    if (cached != null && cached.choices.isNotEmpty) {
      return await _launchExtractedOnlineWatch(item, cached);
    }

    // Tier 2 (0ms): Fresh persisted stream snapshot (works across cold app restarts).
    // Immediately kick off a deduplicated background refresh so if the snapshot 403s
    // (e.g. IP change), fresh URLs are already waiting with zero delay.
    if (item.isStreamSnapshotFresh() && !isAudioStreamUrl(item.streamUrl)) {
      unawaited(extractOnlineWatchStream(pageUrl));
      final isGvSnap = item.streamUrl.toLowerCase().contains('googlevideo.com');
      final snapRef = item.referer.isNotEmpty ? item.referer : (isGvSnap ? '' : pageUrl);
      openVideoPlayer(
        VideoPlayerLaunchRequest(
          queue: [
            VideoQueueEntry(
              url: item.streamUrl,
              audioUrl: item.audioUrl,
              pageUrl: pageUrl,
              title: effTitle,
              folder: effFolder,
              qualityTag: item.qualityTag,
              posterUrl: item.thumbnailUrl,
              durationMs: effDurMs,
              ua: item.ua,
              referer: snapRef,
              origin: item.origin,
              cookie: item.cookie,
              startPosMs: smartStartMs,
              isLocal: false,
              isHls: item.isHls,
              isDash: item.isDash,
            ),
          ],
          bgPlay: backgroundPlay,
        ),
      );
      return true;
    }

    // Tier 3 (0ms UI Shell): Open Aurex Video Player immediately with cached thumbnail &
    // saved resume position while parallel extraction + hidden headless WebView rescue runs
    // in the background — zero Media Hub wait and zero forced bounce to a visible browser tab.
    unawaited(extractOnlineWatchStream(pageUrl));
    openVideoPlayer(
      VideoPlayerLaunchRequest(
        queue: [
          VideoQueueEntry(
            url: '',
            pageUrl: pageUrl,
            title: effTitle,
            folder: effFolder,
            qualityTag: item.qualityTag,
            posterUrl: item.thumbnailUrl,
            durationMs: effDurMs,
            ua: item.ua,
            referer: item.referer.isNotEmpty ? item.referer : pageUrl,
            origin: item.origin,
            cookie: item.cookie,
            startPosMs: smartStartMs,
            isLocal: false,
          ),
        ],
        bgPlay: backgroundPlay,
      ),
    );
    return true;
  }

  Future<bool> _launchExtractedOnlineWatch(
    OnlineWatchItem item,
    ExtractedPageMedia extracted,
  ) async {
    final pageUrl = item.pageUrl.trim();
    final freshThumb = extracted.thumbnailUrl.trim();
    final resolvedThumb = freshThumb.isNotEmpty ? freshThumb : item.thumbnailUrl;
    final best = _pickBestPlayableChoice(extracted.choices, pageUrl);
    final effTitle = item.title.isNotEmpty ? item.title : extracted.title;
    if (best.isAudioOnly || isAudioStreamUrl(best.url)) {
      await openAudioInAurexPlayer(
        url: best.audioUrl.isNotEmpty ? best.audioUrl : best.url,
        title: effTitle,
        artist: hostOfUrl(pageUrl).replaceFirst('www.', ''),
        ua: best.ua,
        referer: best.referer.isNotEmpty ? best.referer : pageUrl,
        origin: best.origin,
        cookie: best.cookie,
        isHls: best.isHls,
        isDash: best.isDash,
        thumbnailUrl: resolvedThumb,
        pageUrl: pageUrl,
        startPosMs: _smartResumePosMs(item.positionSec, item.durationSec),
      );
      return true;
    }
    final isGvBest = best.url.toLowerCase().contains('googlevideo.com');
    final bestRef = best.referer.isNotEmpty ? best.referer : (isGvBest ? '' : pageUrl);
    updateOnlineWatchStreamSnapshot(
      pageUrl: pageUrl,
      streamUrl: best.url,
      audioUrl: best.audioUrl,
      ua: best.ua,
      referer: bestRef,
      origin: best.origin,
      cookie: best.cookie,
      isHls: best.isHls,
      isDash: best.isDash,
      qualityTag: best.label,
      thumbnailUrl: resolvedThumb,
    );
    final effDurMs = extracted.durationSec > 0
        ? extracted.durationSec * 1000
        : (item.durationSec * 1000).round();
    final rawPosMs = (item.positionSec * 1000).round();
    final smartStartMs = (effDurMs > 0 && rawPosMs >= (effDurMs * 0.96).round()) ? 0 : rawPosMs;
    openVideoPlayer(
      VideoPlayerLaunchRequest(
        queue: [
          VideoQueueEntry(
            url: best.url,
            audioUrl: best.audioUrl,
            pageUrl: pageUrl,
            title: effTitle,
            folder: hostOfUrl(pageUrl).replaceFirst('www.', ''),
            qualityTag: best.label,
            posterUrl: resolvedThumb,
            durationMs: effDurMs,
            ua: best.ua,
            referer: best.referer.isNotEmpty ? best.referer : pageUrl,
            origin: best.origin,
            cookie: best.cookie,
            subtitleUrl: best.subtitleTracks.isNotEmpty ? best.subtitleTracks.first.url : '',
            subtitleTracks: best.subtitleTracks,
            startPosMs: smartStartMs,
            isLocal: false,
            isHls: best.isHls,
            isDash: best.isDash,
            streamChoices: extracted.choices,
          ),
        ],
        bgPlay: backgroundPlay,
      ),
    );
    return true;
  }

  Future<void> refreshMediaHub({bool force = false}) async {
    mediaScanning = true;
    notifyListeners();
    try {
      final results = await Future.wait<dynamic>([
        NativeBridge.scanLocalMedia(force: force),
        NativeBridge.hasAllFilesAccess(),
      ]);
      final data = results[0] as Map<String, dynamic>;
      mediaAllFilesAccess = results[1] as bool;
      mediaPermGranted = (data['hasPermission'] as bool?) ?? false;
      final vids = (data['videos'] as List?) ?? const [];
      final auds = (data['audios'] as List?) ?? const [];
      final rMap = (data['resumeMap'] as Map?) ?? const {};

      final pendingLocalUris = _pendingLocalDeletes.map((e) => e.uri).toSet();
      localVideos
        ..clear()
        ..addAll(vids
            .whereType<Map>()
            .map(LocalMediaItem.fromMap)
            .where((e) => !pendingLocalUris.contains(e.uri)));
      localAudios
        ..clear()
        ..addAll(auds
            .whereType<Map>()
            .map(LocalMediaItem.fromMap)
            .where((e) => !pendingLocalUris.contains(e.uri)));
      localResumeMap.clear();
      rMap.forEach((k, v) {
        if (k is String && v is Map) {
          localResumeMap[k] = LocalResumeEntry(
            posMs: (v['posMs'] as num?)?.toInt() ?? 0,
            durMs: (v['durMs'] as num?)?.toInt() ?? 0,
            ts: (v['ts'] as num?)?.toInt() ?? 0,
          );
        }
      });
      localAudioResumeMap.forEach((k, v) {
        final cur = localResumeMap[k];
        if (cur == null || v.ts >= cur.ts) {
          localResumeMap[k] = v;
        }
      });
      if (vaultUnlocked) {
        await refreshVideoVault();
      }
    } finally {
      mediaScanning = false;
      notifyListeners();
    }
  }

  Future<void> requestMediaPermissionsAndScan() async {
    final granted = await NativeBridge.requestMediaPermissions();
    mediaPermGranted = granted;
    await refreshMediaHub(force: true);
  }

  Future<void> openAllFilesAccessSettings() async {
    await NativeBridge.openAllFilesAccessSettings();
  }

  void toggleFavoriteMedia(String uri) {
    if (favoriteMediaUris.contains(uri)) {
      favoriteMediaUris.remove(uri);
    } else {
      favoriteMediaUris.add(uri);
    }
    unawaited(_persistOnlineWatchHistory());
    notifyListeners();
  }

  void playLocalMedia(LocalMediaItem item) {
    final sameFolder = localVideos.where((v) => v.folder == item.folder).toList();
    final source = sameFolder.length > 1 ? sameFolder : [item];
    var startIdx = source.indexWhere((v) => v.uri == item.uri);
    if (startIdx < 0) startIdx = 0;
    final entries = source.map((v) {
      final res = resumeForLocalMedia(v);
      final rawPos = res?.posMs ?? 0;
      final dur = v.durationMs > 0 ? v.durationMs : (res?.durMs ?? 0);
      final smartStart = (dur > 0 && rawPos >= (dur * 0.96).round()) ? 0 : rawPos;
      return VideoQueueEntry(
        url: v.uri,
        fallbackPath: v.filePath,
        fileName: v.fileName,
        title: v.title,
        folder: '${v.folder} folder',
        qualityTag: v.resTag,
        durationMs: v.durationMs,
        resumeKey: v.uri,
        startPosMs: smartStart,
        isLocal: true,
        videoWidth: v.width,
        videoHeight: v.height,
      );
    }).toList();
    openVideoPlayer(
      VideoPlayerLaunchRequest(queue: entries, startIndex: startIdx, bgPlay: backgroundPlay),
    );
  }

  Future<void> removeLocalContinueWatching(String uri) async {
    final keysToClear = <String>{uri};
    for (final v in localVideos) {
      if (v.uri == uri) {
        if (v.filePath.isNotEmpty) keysToClear.add(v.filePath);
        final fnLower = v.fileName.trim().toLowerCase();
        if (fnLower.isNotEmpty) {
          final suffix = '/$fnLower';
          for (final k in localResumeMap.keys) {
            final kl = k.trim().toLowerCase();
            if (kl == fnLower || kl.endsWith(suffix)) keysToClear.add(k);
          }
        }
        break;
      }
    }
    for (final k in keysToClear) {
      localResumeMap.remove(k);
      await NativeBridge.clearLocalResume(key: k);
    }
    notifyListeners();
  }

  Future<void> clearAllLocalContinueWatching() async {
    localResumeMap.clear();
    await NativeBridge.clearLocalResume();
    notify('Continue watching cleared');
    notifyListeners();
  }

  Future<void> shareLocalMedia(LocalMediaItem item) async {
    final ok = await NativeBridge.shareLocalMedia(item.uri, mime: item.mime);
    if (!ok) notify('Could not share media file');
  }


  Future<void> flushPendingMediaDeletes() async {
    _pendingMediaDeleteTimer?.cancel();
    _pendingMediaDeleteTimer = null;
    if (_pendingLocalDeletes.isEmpty && _pendingVaultDeletes.isEmpty) return;

    final localBatch = List<LocalMediaItem>.from(_pendingLocalDeletes);
    final savedVideoResumes = Map<String, LocalResumeEntry>.from(_pendingLocalVideoResumes);
    final savedAudioResumes = Map<String, LocalResumeEntry>.from(_pendingLocalAudioResumes);
    final savedFavs = Set<String>.from(_pendingLocalFavorites);
    final vaultBatch = List<VaultMediaItem>.from(_pendingVaultDeletes);

    _pendingLocalDeletes.clear();
    _pendingLocalVideoResumes.clear();
    _pendingLocalAudioResumes.clear();
    _pendingLocalFavorites.clear();
    _pendingVaultDeletes.clear();

    var failedLocal = 0;
    for (final it in localBatch) {
      final ok = await NativeBridge.deleteLocalMedia(it.uri);
      if (!ok) {
        failedLocal++;
        final target = it.isVideo ? localVideos : localAudios;
        if (!target.any((e) => e.uri == it.uri)) target.insert(0, it);
        final vr = savedVideoResumes[it.uri];
        if (vr != null) localResumeMap[it.uri] = vr;
        final ar = savedAudioResumes[it.uri];
        if (ar != null) localAudioResumeMap[it.uri] = ar;
        if (savedFavs.contains(it.uri)) favoriteMediaUris.add(it.uri);
      }
    }
    if (failedLocal > 0) {
      notify('Could not delete $failedLocal file${failedLocal == 1 ? '' : 's'} — enable All files access');
      notifyListeners();
    }

    var failedVault = 0;
    for (final it in vaultBatch) {
      final ok = await NativeBridge.vaultDelete(it.id);
      if (!ok) {
        failedVault++;
        if (vaultUnlocked && !vaultItems.any((e) => e.id == it.id)) {
          vaultItems.insert(0, it);
        }
      }
    }
    if (failedVault > 0) {
      notify('Could not delete $failedVault vault item${failedVault == 1 ? '' : 's'}');
      notifyListeners();
    }
  }

  void undoPendingMediaDeletes() {
    _pendingMediaDeleteTimer?.cancel();
    _pendingMediaDeleteTimer = null;
    if (_pendingLocalDeletes.isEmpty && _pendingVaultDeletes.isEmpty) return;

    var restored = 0;
    for (final it in _pendingLocalDeletes.reversed) {
      final target = it.isVideo ? localVideos : localAudios;
      if (!target.any((e) => e.uri == it.uri)) {
        target.insert(0, it);
        restored++;
      }
      final vr = _pendingLocalVideoResumes[it.uri];
      if (vr != null) localResumeMap[it.uri] = vr;
      final ar = _pendingLocalAudioResumes[it.uri];
      if (ar != null) localAudioResumeMap[it.uri] = ar;
      if (_pendingLocalFavorites.contains(it.uri)) favoriteMediaUris.add(it.uri);
    }
    for (final it in _pendingVaultDeletes.reversed) {
      if (vaultUnlocked && !vaultItems.any((e) => e.id == it.id)) {
        vaultItems.insert(0, it);
        restored++;
      }
    }
    _pendingLocalDeletes.clear();
    _pendingLocalVideoResumes.clear();
    _pendingLocalAudioResumes.clear();
    _pendingLocalFavorites.clear();
    _pendingVaultDeletes.clear();

    notifyListeners();
    if (restored > 0) {
      notify(restored == 1 ? 'Restored' : 'Restored $restored items');
    }
  }

  Future<bool> deleteLocalMedia(LocalMediaItem item) async {
    await deleteLocalMediaBatch([item]);
    return true;
  }

  Future<void> deleteLocalMediaBatch(List<LocalMediaItem> items) async {
    if (items.isEmpty) return;
    await flushPendingMediaDeletes();
    for (final it in items) {
      _pendingLocalDeletes.add(it);
      final vr = localResumeMap.remove(it.uri);
      if (vr != null) _pendingLocalVideoResumes[it.uri] = vr;
      final ar = localAudioResumeMap.remove(it.uri);
      if (ar != null) _pendingLocalAudioResumes[it.uri] = ar;
      if (favoriteMediaUris.remove(it.uri)) _pendingLocalFavorites.add(it.uri);
      localVideos.removeWhere((e) => e.uri == it.uri);
      localAudios.removeWhere((e) => e.uri == it.uri);
    }
    notifyListeners();
    final msg = items.length == 1
        ? 'Deleted ${items.first.title}'
        : 'Deleted ${items.length} items';
    notify(msg, actionLabel: 'Undo', onAction: undoPendingMediaDeletes);
    _pendingMediaDeleteTimer = Timer(const Duration(milliseconds: 4800), () {
      unawaited(flushPendingMediaDeletes());
    });
  }

  Future<void> hideLocalMediaToVault(LocalMediaItem item) async {
    notify('Moving to Private Video Vault…');
    final res = await NativeBridge.vaultHide(
      source: item.uri,
      title: item.title,
      originalName: item.fileName,
      mime: item.mime,
      durationMs: item.durationMs,
      isVideo: item.isVideo,
    );
    if (res['ok'] == true) {
      notify('Hidden in Private Video Vault');
      await refreshMediaHub(force: true);
      if (vaultUnlocked) await refreshVideoVault();
    } else {
      notify((res['error'] as String?) ?? 'Could not hide media');
    }
  }

  Future<void> hideLocalMediaBatchToVault(List<LocalMediaItem> items) async {
    if (items.isEmpty) return;
    notify('Hiding ${items.length} item${items.length == 1 ? '' : 's'} in Vault…');
    var hidden = 0;
    for (final item in items) {
      final res = await NativeBridge.vaultHide(
        source: item.uri,
        title: item.title,
        originalName: item.fileName,
        mime: item.mime,
        durationMs: item.durationMs,
        isVideo: item.isVideo,
      );
      if (res['ok'] == true) hidden++;
    }
    if (hidden > 0) {
      notify('Hidden $hidden item${hidden == 1 ? '' : 's'} in Private Vault');
      await refreshMediaHub(force: true);
      if (vaultUnlocked) await refreshVideoVault();
    } else {
      notify('Could not hide selected media');
    }
  }

  Future<bool> unlockVideoVault() async {
    if (vaultUnlocked) {
      await refreshVideoVault();
      return true;
    }
    final ok = await NativeBridge.verifyDeviceAuth(
      title: 'Unlock Video Vault',
      subtitle: 'Use fingerprint, face, or phone PIN to open hidden media',
    );
    if (!ok) {
      notify('Vault unlock cancelled');
      return false;
    }
    vaultUnlocked = true;
    await refreshVideoVault();
    notifyListeners();
    return true;
  }

  void lockVideoVault() {
    unawaited(flushPendingMediaDeletes());
    vaultUnlocked = false;
    vaultItems.clear();
    MediaCoordinator.instance.releaseIfOwner(MediaOwner.playerVideo);
    unawaited(NativeBridge.vaultClearShareCache());
    notifyListeners();
  }

  Future<void> refreshVideoVault() async {
    final items = await VideoVaultEngine.listItems();
    final pendingIds = _pendingVaultDeletes.map((e) => e.id).toSet();
    vaultItems
      ..clear()
      ..addAll(pendingIds.isEmpty ? items : items.where((e) => !pendingIds.contains(e.id)));
    notifyListeners();
  }

  void playVaultItem(VaultMediaItem item, {List<VaultMediaItem>? queueItems}) {
    if (!vaultUnlocked) return;
    final src = (queueItems != null && queueItems.isNotEmpty) ? queueItems : vaultItems;
    final list = src.isNotEmpty ? src : [item];
    var startIdx = list.indexWhere((e) => e.id == item.id);
    if (startIdx < 0) startIdx = 0;
    openVideoPlayer(
      VideoPlayerLaunchRequest(
        queue: list
            .map((e) => VideoQueueEntry(
                  url: e.vaultPath,
                  title: e.title,
                  folder: 'Private Vault',
                  durationMs: e.durationMs,
                  isLocal: true,
                ))
            .toList(),
        startIndex: startIdx,
        bgPlay: false,
        secure: true,
      ),
    );
  }

  Future<void> shareVaultItem(VaultMediaItem item) async {
    final res = await NativeBridge.vaultShare(item.id);
    if (res['ok'] != true) {
      notify((res['error'] as String?) ?? 'Could not share vault item');
    }
  }

  Future<void> exportVaultItem(VaultMediaItem item) async {
    final res = await NativeBridge.vaultExport(item.id);
    if (res['ok'] == true) {
      notify('Restored to Gallery · ${item.originalName}');
      await refreshVideoVault();
      await refreshMediaHub(force: true);
    } else {
      notify((res['error'] as String?) ?? 'Could not restore item');
    }
  }

  Future<void> exportVaultBatch(List<VaultMediaItem> items) async {
    if (items.isEmpty) return;
    var restored = 0;
    for (final it in items) {
      final res = await NativeBridge.vaultExport(it.id);
      if (res['ok'] == true) restored++;
    }
    if (restored > 0) {
      notify('Restored $restored item${restored == 1 ? '' : 's'} to Gallery');
      await refreshVideoVault();
      await refreshMediaHub(force: true);
    }
  }

  Future<void> deleteVaultItem(VaultMediaItem item) async {
    await deleteVaultBatch([item]);
  }

  Future<void> deleteVaultBatch(List<VaultMediaItem> items) async {
    if (items.isEmpty) return;
    await flushPendingMediaDeletes();
    for (final it in items) {
      _pendingVaultDeletes.add(it);
      vaultItems.removeWhere((e) => e.id == it.id);
    }
    notifyListeners();
    final msg = items.length == 1
        ? 'Deleted ${items.first.title}'
        : 'Deleted ${items.length} items';
    notify(msg, actionLabel: 'Undo', onAction: undoPendingMediaDeletes);
    _pendingMediaDeleteTimer = Timer(const Duration(milliseconds: 4800), () {
      unawaited(flushPendingMediaDeletes());
    });
  }



  // ── Part 16: Dedicated Audio Player & In-Page Floating Inline Mini-PiP ──

  Future<void> playAudioQueue(
    List<AudioTrackItem> tracks, {
    int startIndex = 0,
    bool shuffle = false,
    int startPositionMs = 0,
  }) async {
    if (tracks.isEmpty) return;
    webAudioPlayerTabId = null;
    for (final t in tracks) {
      if (t.thumbnailUrl.isNotEmpty || t.pageUrl.isNotEmpty) {
        _nativeAudioMetaByUri[t.uri] = (thumbnailUrl: t.thumbnailUrl, pageUrl: t.pageUrl);
      }
    }
    MediaCoordinator.instance.claim(MediaOwner.audioEngine);
    await NativeBridge.audioPlayQueue(
      tracks: tracks.map((t) => t.toMap()).toList(),
      startIndex: startIndex,
      shuffle: shuffle,
      startPositionMs: startPositionMs,
    );
  }

  Future<void> playLocalVideoAsAudio(LocalMediaItem item) async {
    await playAudioQueue([
      AudioTrackItem(
        uri: item.uri,
        title: item.title,
        artist: item.folder.isNotEmpty ? '${item.folder} · Audio mode' : 'Video as audio',
      ),
    ]);
    notify('Playing audio in background');
  }

  void openInlineMiniPip({
    required String url,
    String audioUrl = '',
    String pageUrl = '',
    required String title,
    String ua = '',
    String referer = '',
    String origin = '',
    String cookie = '',
    String subtitleUrl = '',
    int startPosMs = 0,
    bool isHls = false,
    bool isDash = false,
    int videoWidth = 0,
    int videoHeight = 0,
    bool incognito = false,
  }) {
    if (url.trim().isEmpty || inPipMode) return;
    MediaCoordinator.instance.claim(MediaOwner.localVideoPip);
    PipController.instance.attachLocal(
      url: url.trim(),
      title: title.trim().isEmpty ? 'Video' : title.trim(),
      pageUrl: pageUrl.isNotEmpty ? pageUrl : referer,
      hostLabel: referer.isNotEmpty ? hostOfUrl(referer).replaceFirst('www.', '') : 'Video',
      isLocal: !url.trim().startsWith('http'),
      startPosMs: startPosMs,
    );
    inlinePip = InlinePipData(
      id: _nextInlinePipId++,
      url: url.trim(),
      audioUrl: audioUrl.trim(),
      pageUrl: pageUrl.trim(),
      title: title.trim().isEmpty ? 'Video' : title.trim(),
      ua: ua,
      referer: referer,
      origin: origin,
      cookie: cookie,
      subtitleUrl: subtitleUrl,
      startPosMs: startPosMs,
      isHls: isHls,
      isDash: isDash,
      videoWidth: videoWidth,
      videoHeight: videoHeight,
      incognito: incognito,
    );
    notifyListeners();
  }

  void openInlineWebPlayer(BrowserTab tab) {
    if (tab.isHome || inPipMode) return;
    final idx = tabs.indexWhere((t) => t.id == tab.id);
    if (idx >= 0 && idx != currentIndex) {
      currentIndex = idx;
    }
    if (inlinePip?.liveWebTabId == tab.id) {
      unawaited(webControllers[tab.id]?.armSeamlessReparent(4500));
      inlinePip = null;
      PipController.instance.close();
    }
    unawaited(webControllers[tab.id]?.setActive());
    // Cover the viewport with the persistent black layer BEFORE system bars,
    // SafeArea, orientation, or CSS layout change so the page never jumps.
    setFullscreenPhase(FullscreenPhase.entering, reason: 'openInlineWebPlayer');
    inlineWebPlayerTabId = tab.id;
    syncActiveTabPipState(force: true);
    notifyListeners();
  }

  void closeInlineWebPlayer({bool keepCoverForExit = false}) {
    if (inlineWebPlayerTabId == null) {
      if (!keepCoverForExit && fullscreenPhase != FullscreenPhase.idle) {
        setFullscreenPhase(FullscreenPhase.idle, reason: 'closeInlineWebPlayer_noop');
      }
      return;
    }
    inlineWebPlayerTabId = null;
    if (!keepCoverForExit) {
      setFullscreenPhase(FullscreenPhase.idle, reason: 'closeInlineWebPlayer_immediate');
    }
    syncActiveTabPipState(force: true);
    notifyListeners();
  }

  void openLiveWebMiniPip(BrowserTab tab, {bool switchTab = true, bool fromRoute = false}) {
    if (tab.isHome || inPipMode || tab.incognito) return;
    AppLog.crumb('MiniPiP', 'open host=${hostOfUrl(tab.url)} fromRoute=$fromRoute');
    if (inlinePip != null && inlinePip!.liveWebTabId != tab.id) {
      closeInlineMiniPip(resumePage: false);
    }
    webAudioPillTabId = null;
    _webAudioPillCameFromPip = false;
    _floatingMediaFromRoute = fromRoute;
    final wv = webControllers[tab.id];
    unawaited(wv?.setPipLowPower(false));
    unawaited(wv?.setPaused(false));
    unawaited(wv?.armSeamlessReparent(4500));
    unawaited(wv?.pipCommand('try{if(window.__lqPip){if(window.__lqPip.setAudioMode)window.__lqPip.setAudioMode(false);window.__lqPip.enter(true);window.__lqPip.resume&&window.__lqPip.resume();}var vs=document.getElementsByTagName("video");for(var i=0;i<vs.length;i++){if(vs[i].videoWidth>32){vs[i].style.setProperty("object-fit","cover","important");}}}catch(e){}'));
    for (final ms in const [220, 620]) {
      Future<void>.delayed(Duration(milliseconds: ms), () {
        if (inlinePip?.liveWebTabId == tab.id && PipController.instance.snapshot.playing) {
          unawaited(webControllers[tab.id]?.pipCommand('try{if(window.__lqPip&&window.__lqPip.resume)window.__lqPip.resume();}catch(e){}'));
        }
      });
    }
    inlineWebPlayerTabId = null;
    final hasNext = PipController.hasNextHintForUrl(tab.url);
    PipController.instance.attachOnline(
      tabId: tab.id,
      url: tab.url,
      title: tab.displayTitle,
      hostLabel: hostOfUrl(tab.url).replaceFirst('www.', ''),
      playing: true,
      hasNext: hasNext,
    );
    inlinePip = InlinePipData(
      id: _nextInlinePipId++,
      url: tab.url,
      pageUrl: tab.url,
      title: tab.displayTitle,
      referer: tab.url,
      liveWebTabId: tab.id,
      videoWidth: tab.videoWidth,
      videoHeight: tab.videoHeight,
      incognito: tab.incognito,
    );
    if (!switchTab) {
      syncActiveTabPipState(force: true);
      notifyListeners();
      return;
    }
    final otherIdx = tabs.indexWhere((t) => t.id != tab.id && t.incognito == tab.incognito);
    if (otherIdx >= 0) {
      currentIndex = otherIdx;
      syncActiveTabPipState(force: true);
      notifyListeners();
    } else {
      openNewTab(incognito: tab.incognito, select: true);
    }
  }

  Future<void> miniPipPlayNext() async {
    final cur = inlinePip;
    if (cur == null || !cur.isLiveWeb) return;
    final wv = webControllers[cur.liveWebTabId!];
    if (wv == null) return;
    await wv.pipCommand('try{if(window.__lqPip&&window.__lqPip.next)window.__lqPip.next();}catch(e){}');
  }

  void closeInlineMiniPip({int? posMs, bool resumePage = false}) {
    final cur = inlinePip;
    if (cur == null) return;
    if (cur.isLiveWeb) {
      final wv = webControllers[cur.liveWebTabId!];
      unawaited(wv?.armSeamlessReparent(4500));
      unawaited(wv?.pipCommand('try{if(window.__lqPip){window.__lqPip.exit();${resumePage ? '' : 'window.__lqPip.setPlay(false);'}}}catch(e){}'));
    }
    inlinePip = null;
    _floatingMediaFromRoute = false;
    PipController.instance.close();
    MediaCoordinator.instance.releaseIfOwner(MediaOwner.localVideoPip);
    if (PlayerSyncEngine.instance.hasOwner) {
      unawaited(PlayerSyncEngine.instance.release(
        posMs: posMs ?? -1,
        resumePlaying: resumePage,
        seek: posMs != null && posMs >= 0,
      ));
    }
    _syncAutoplayGuards();
    syncActiveTabPipState(force: true);
    notifyListeners();
  }

  Future<void> handoffInlinePipToAudio() async {
    final cur = inlinePip;
    if (cur == null) return;
    if (cur.isLiveWeb) {
      final tid = cur.liveWebTabId!;
      final wasFromRoute = _floatingMediaFromRoute;
      final wv = webControllers[tid];
      // Atomic zero-reparent swap: keep TabWebViewHost mounted in _AppFloatingMediaLayer
      // (overlayHostedTabId stays tid -> tid) and skip window.__lqPip.exit() so Chromium
      // never detaches, never fires resize, and never drops a single audio frame.
      unawaited(wv?.armSeamlessReparent(4500));
      unawaited(wv?.setPipLowPower(true));
      webAudioPillTabId = tid;
      _webAudioPillCameFromPip = true;
      _floatingMediaFromRoute = wasFromRoute;
      inlinePip = null;
      PipController.instance.close();
      MediaCoordinator.instance.releaseIfOwner(MediaOwner.localVideoPip);
      unawaited(wv?.setPaused(false));
      _syncAutoplayGuards();
      syncActiveTabPipState(force: true);
      mediaRevision.value++;
      notifyListeners();
      notify('Audio mode · Playing in background');
      return;
    }
    closeInlineMiniPip();
    await playAudioQueue([
      AudioTrackItem(
        uri: cur.url,
        title: cur.title,
        artist: cur.referer.isNotEmpty ? hostOfUrl(cur.referer).replaceFirst('www.', '') : 'Audio mode',
        ua: cur.ua,
        referer: cur.referer,
        cookie: cur.cookie,
      ),
    ]);
    notify('Switched to background audio');
  }

  void handoffWebAudioPillToPip() {
    final tab = webAudioPillTab;
    if (tab == null || !webAudioPillCanConvertToPip) return;
    final wasFromRoute = _floatingMediaFromRoute;
    openLiveWebMiniPip(tab, switchTab: false, fromRoute: wasFromRoute);
  }

  void expandInlinePipToFull(
    int currentPosMs, {
    int videoWidth = 0,
    int videoHeight = 0,
  }) {
    final cur = inlinePip;
    if (cur == null) return;
    if (cur.isLiveWeb) {
      final tid = cur.liveWebTabId!;
      final idx = tabs.indexWhere((t) => t.id == tid);
      unawaited(webControllers[tid]?.armSeamlessReparent(4500));
      inlinePip = null;
      _floatingMediaFromRoute = false;
      PipController.instance.close();
      if (idx >= 0) {
        currentIndex = idx;
        inlineWebPlayerTabId = tid;
        unawaited(webControllers[tid]?.setActive());
        syncActiveTabPipState(force: true);
      }
      notifyListeners();
      return;
    }
    PipController.instance.markExpandingToFull(true);
    inlinePip = null;
    PipController.instance.close();
    openVideoPlayer(
      VideoPlayerLaunchRequest(
        queue: [
          VideoQueueEntry(
            url: cur.url,
            audioUrl: cur.audioUrl,
            pageUrl: cur.pageUrl,
            title: cur.title,
            folder: cur.referer.isNotEmpty ? hostOfUrl(cur.referer).replaceFirst('www.', '') : 'Aurex Player',
            ua: cur.ua,
            referer: cur.referer,
            origin: cur.origin,
            cookie: cur.cookie,
            subtitleUrl: cur.subtitleUrl,
            startPosMs: currentPosMs,
            isLocal: !cur.url.startsWith('http'),
            isHls: cur.isHls,
            isDash: cur.isDash,
            videoWidth: videoWidth > 0 ? videoWidth : cur.videoWidth,
            videoHeight: videoHeight > 0 ? videoHeight : cur.videoHeight,
          ),
        ],
        incognito: cur.incognito,
        bgPlay: backgroundPlay,
      ),
    );
  }



  // ── Part 19: Media Hub Custom Playlists (Video & Audio CRUD) ──

  List<MediaPlaylist> playlistsFor(bool isVideo) => isVideo ? videoPlaylists : audioPlaylists;

  Future<void> _persistMediaPlaylists() async {
    final sp = await AurexPrefs.get();
    await sp.setString('video_playlists_v1', jsonEncode(videoPlaylists.map((p) => p.toJson()).toList()));
    await sp.setString('audio_playlists_v1', jsonEncode(audioPlaylists.map((p) => p.toJson()).toList()));
  }

  void createMediaPlaylist({required bool isVideo, required String name}) {
    final clean = name.trim();
    if (clean.isEmpty) return;
    final list = playlistsFor(isVideo);
    list.insert(
      0,
      MediaPlaylist(
        id: 'pl_${DateTime.now().millisecondsSinceEpoch}',
        name: clean.length > 40 ? clean.substring(0, 40) : clean,
        uris: [],
        isVideo: isVideo,
        createdAtMs: DateTime.now().millisecondsSinceEpoch,
      ),
    );
    unawaited(_persistMediaPlaylists());
    notify('Created playlist "$clean"');
    notifyListeners();
  }

  void renameMediaPlaylist({required bool isVideo, required String id, required String newName}) {
    final clean = newName.trim();
    if (clean.isEmpty) return;
    final list = playlistsFor(isVideo);
    for (final pl in list) {
      if (pl.id == id) {
        pl.name = clean.length > 40 ? clean.substring(0, 40) : clean;
        unawaited(_persistMediaPlaylists());
        notify('Renamed playlist');
        notifyListeners();
        return;
      }
    }
  }

  void deleteMediaPlaylist({required bool isVideo, required String id}) {
    final list = playlistsFor(isVideo);
    list.removeWhere((p) => p.id == id);
    unawaited(_persistMediaPlaylists());
    notify('Playlist deleted');
    notifyListeners();
  }

  void toggleUriInMediaPlaylist({required bool isVideo, required String playlistId, required String uri}) {
    final list = playlistsFor(isVideo);
    for (final pl in list) {
      if (pl.id == playlistId) {
        if (pl.uris.contains(uri)) {
          pl.uris.remove(uri);
          notify('Removed from ${pl.name}');
        } else {
          pl.uris.add(uri);
          notify('Added to ${pl.name}');
        }
        unawaited(_persistMediaPlaylists());
        notifyListeners();
        return;
      }
    }
  }



}
