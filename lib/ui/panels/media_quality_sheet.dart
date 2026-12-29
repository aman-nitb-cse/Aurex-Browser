part of '../panels_sheet.dart';

// ==============================================================================
// iOS 27 LIQUID GLASS `MediaQualitySheet` (Compact Right-Anchored Floating Popover)
// ==============================================================================

class MediaQualitySheet extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final bool asPopover;
  final VoidCallback? onDismiss;

  const MediaQualitySheet({
    super.key,
    required this.ctrl,
    required this.tab,
    this.asPopover = false,
    this.onDismiss,
  });

  @override
  State<MediaQualitySheet> createState() => _MediaQualitySheetState();
}

class _MediaQualitySheetState extends State<MediaQualitySheet> {
  bool _loading = true;
  int _tabMode = 0; // 0 = Video, 1 = Audio, 2 = Images, 3 = Files
  String? _resolveError;
  List<PageImageItem> _pageImages = const [];
  List<({String url, String name, String ext})> _pageFiles = const [];
  final Set<String> _selectedFileUrls = <String>{};
  String _resolvedTitle = '';
  String _resolvedPageUrl = '';
  String _resolvedThumbUrl = '';
  final List<MediaQualityChoice> _choices = [];
  String? _selectedAudioUrl;
  MediaTrackOption? _selectedSubtitle;
  Timer? _liveRefreshTimer;
  int _lastSeenStreamCount = 0;
  bool _resolving = false;

  void _closeSheet() {
    if (widget.onDismiss != null) {
      widget.onDismiss!();
    } else if (mounted) {
      Navigator.pop(context);
    }
  }

  void _onMediaRevisionChanged() {
    if (!mounted) return;
    final curCount = widget.tab.detectedStreams.length + widget.tab.ytCapturedStreams.length;
    if (curCount <= _lastSeenStreamCount) return;
    _lastSeenStreamCount = curCount;
    _liveRefreshTimer?.cancel();
    _liveRefreshTimer = Timer(const Duration(milliseconds: 450), () {
      if (mounted && !_resolving) _resolve();
    });
  }

  @override
  void initState() {
    super.initState();
    _resolvedPageUrl = widget.tab.url;
    _resolvedTitle = widget.tab.displayTitle;
    _lastSeenStreamCount = widget.tab.detectedStreams.length + widget.tab.ytCapturedStreams.length;
    widget.ctrl.mediaRevision.addListener(_onMediaRevisionChanged);
    final cached = SocialMediaExtractor.peekCached(widget.tab.url);
    if (cached != null && cached.choices.isNotEmpty) {
      if (cached.title.isNotEmpty) _resolvedTitle = cached.title;
      if (cached.thumbnailUrl.isNotEmpty) _resolvedThumbUrl = cached.thumbnailUrl;
      _choices.addAll(cached.choices);
      _choices.sort((a, b) {
        if (a.isAudioOnly != b.isAudioOnly) return a.isAudioOnly ? 1 : -1;
        final hc = b.height.compareTo(a.height);
        if (hc != 0) return hc;
        return b.estBytes.compareTo(a.estBytes);
      });
      _loading = false;
    }
    if (_resolvedThumbUrl.isEmpty) {
      final ytId = MediaToolsEngine.ytThumbIdOf(widget.tab.url);
      if (ytId != null && ytId.isNotEmpty) {
        _resolvedThumbUrl = MediaToolsEngine.ytThumbCandidates(ytId).last;
      }
    }
    _resolve();
  }

  @override
  void dispose() {
    _liveRefreshTimer?.cancel();
    widget.ctrl.mediaRevision.removeListener(_onMediaRevisionChanged);
    super.dispose();
  }

  Future<void> _probeMissingSizes() async {
    final targets = <int>[];
    for (var i = 0; i < _choices.length && targets.length < 8; i++) {
      final c = _choices[i];
      if (c.estBytes <= 0 && !c.isHls && !c.isDash && c.url.startsWith('http')) {
        targets.add(i);
      }
    }
    if (targets.isEmpty) return;
    final results = await Future.wait<int>(
      targets.map((idx) => widget.ctrl.downloads.probeChoiceSize(_choices[idx]).catchError((_) => -1)),
    );
    if (!mounted) return;
    var changed = false;
    for (var k = 0; k < targets.length; k++) {
      final idx = targets[k];
      final sz = results[k];
      if (sz > 0 && idx < _choices.length && _choices[idx].estBytes <= 0) {
        final old = _choices[idx];
        final szStr = formatBytes(sz);
        final nextDetail = old.detail.isEmpty
            ? szStr
            : (old.detail.contains(szStr) ? old.detail : '${old.detail} · $szStr');
        _choices[idx] = MediaQualityChoice(
          label: old.label,
          detail: nextDetail,
          url: old.url,
          audioUrl: old.audioUrl,
          height: old.height,
          estBytes: sz,
          isAudioOnly: old.isAudioOnly,
          isHls: old.isHls,
          isDash: old.isDash,
          dashVideoRepId: old.dashVideoRepId,
          dashAudioRepId: old.dashAudioRepId,
          referer: old.referer,
          origin: old.origin,
          ua: old.ua,
          cookie: old.cookie,
          inlinePlaylist: old.inlinePlaylist,
          audioTracks: old.audioTracks,
          subtitleTracks: old.subtitleTracks,
        );
        changed = true;
      }
    }
    if (changed && mounted) setState(() {});
  }

  Future<void> _resolve({bool forceRefresh = false}) async {
    if (!widget.ctrl.videoDownload) {
      if (mounted) {
        _closeSheet();
        widget.ctrl.notify(VideoPageEngine.videoDlOffHint);
      }
      return;
    }
    _resolving = true;
    if (forceRefresh && mounted) {
      setState(() {
        _loading = true;
        _resolveError = null;
        _choices.clear();
        _pageImages = const [];
      });
    }
    try {
      await SiteQualityPrefs.load();
      final live = await VideoPageEngine.resolveLive(
        fallbackUrl: widget.tab.url,
        fallbackTitle: widget.tab.displayTitle,
        webController: widget.ctrl.webControllers[widget.tab.id],
      );
      _resolvedPageUrl = live.url;
      if (_resolvedTitle.isEmpty || forceRefresh) _resolvedTitle = live.title;
      final streams = widget.tab.detectedStreams.take(8).toList();
      final wv = widget.ctrl.webControllers[widget.tab.id];
      var extracted = await SocialMediaExtractor.extractRichForPage(
        _resolvedPageUrl,
        webController: wv,
        sniffedStreams: widget.tab.ytCapturedStreams,
        forceRefresh: forceRefresh,
      );
      final isDegradedYt = extracted.isYouTube &&
          !extracted.isLive &&
          !(extracted.choices.any((c) => !c.isAudioOnly && c.height >= 480) || extracted.choices.length > 1);
      if (isDegradedYt && !forceRefresh) {
        final upgraded = await SocialMediaExtractor.extractRichForPage(
          _resolvedPageUrl,
          webController: wv,
          sniffedStreams: widget.tab.ytCapturedStreams,
          forceRefresh: true,
        );
        if (upgraded.choices.length > extracted.choices.length ||
            upgraded.choices.any((c) => !c.isAudioOnly && c.height >= 480)) {
          extracted = upgraded;
        }
      }
      if (extracted.title.isNotEmpty) _resolvedTitle = extracted.title;
      if (extracted.thumbnailUrl.isNotEmpty) {
        _resolvedThumbUrl = extracted.thumbnailUrl;
      } else if (_resolvedThumbUrl.isEmpty) {
        final ytId = MediaToolsEngine.ytThumbIdOf(_resolvedPageUrl.isNotEmpty ? _resolvedPageUrl : widget.tab.url);
        if (ytId != null && ytId.isNotEmpty) {
          _resolvedThumbUrl = MediaToolsEngine.ytThumbCandidates(ytId).last;
        }
      }

      final nextChoices = <MediaQualityChoice>[];
      final seenUrls = <String>{};
      final seenKeys = <String, int>{};
      void addDeduped(MediaQualityChoice item) {
        final fmt = item.isHls ? 'HLS' : (item.isDash ? 'DASH' : (item.audioUrl.isNotEmpty ? 'MUX' : 'MP4'));
        final resKey = item.height > 0 ? '${item.height}p' : MediaToolsEngine.playerText(item.label).toUpperCase();
        final semKey = '${item.isAudioOnly ? 'A' : 'V'}|$resKey|$fmt';
        final existingIdx = seenKeys[semKey];
        if (existingIdx == null) {
          if (seenUrls.add('${item.url}|${item.label}|${item.isAudioOnly}')) {
            seenKeys[semKey] = nextChoices.length;
            nextChoices.add(item);
          }
        } else if (item.estBytes > nextChoices[existingIdx].estBytes) {
          nextChoices[existingIdx] = item;
        }
      }

      for (final item in extracted.choices) {
        addDeduped(item);
      }

      final hasRichYt = extracted.choices.any((c) => !c.isAudioOnly && c.height >= 480) || extracted.choices.length > 1;
      final skipSniffedYt = extracted.isYouTube && hasRichYt;
      if (!skipSniffedYt && streams.isNotEmpty) {
        final durSec = extracted.durationSec > 0
            ? extracted.durationSec.toDouble()
            : widget.tab.mediaState.durationSec;
        final batches = await Future.wait<List<MediaQualityChoice>>(
          streams.map((s) => widget.ctrl.downloads.inspectStreamQualities(s, durationSec: durSec).catchError((_) => const <MediaQualityChoice>[])),
        );
        for (final list in batches) {
          for (final item in list) {
            addDeduped(item);
          }
        }
      }
      final hasResolvedHls = nextChoices.any((c) => c.isHls && c.height >= 144);
      if (hasResolvedHls) {
        nextChoices.removeWhere((c) => c.isHls && c.height < 144);
      }
      nextChoices.sort((a, b) {
        if (a.isAudioOnly != b.isAudioOnly) return a.isAudioOnly ? 1 : -1;
        final hc = b.height.compareTo(a.height);
        if (hc != 0) return hc;
        return b.estBytes.compareTo(a.estBytes);
      });
      if (mounted) {
        setState(() {
          if (nextChoices.isNotEmpty || forceRefresh) {
            _choices
              ..clear()
              ..addAll(nextChoices);
          }
          _loading = false;
          _resolveError = null;
        });
        unawaited(_probeMissingSizes());
      }
      final playableVids = _choices.where((c) => !c.isAudioOnly && c.url.startsWith('http')).toList();
      if (playableVids.isNotEmpty) {
        final top = playableVids.first;
        unawaited(NativeBridge.prewarmPlayer(
          url: top.url,
          audioUrl: top.audioUrl,
          ua: top.ua,
          referer: top.referer.isNotEmpty ? top.referer : widget.tab.url,
          origin: top.origin,
          cookie: top.cookie,
          isHls: top.isHls,
          isDash: top.isDash,
          startPosMs: (widget.tab.mediaState.currentTimeSec * 1000).round(),
        ));
      }
      unawaited(widget.ctrl.harvestPageImages(widget.tab, extraUrls: extracted.imageUrls).then((imgs) {
        if (!mounted) return;
        setState(() => _pageImages = imgs);
      }).catchError((_) {}));
      if (wv != null) {
        unawaited(wv.evaluateJs(r'''(function(){try{var re=/\.(pdf|zip|rar|7z|tar|gz|apk|xapk|mp3|m4a|flac|wav|mp4|mkv|webm|mov|iso|docx|xlsx|pptx|epub|csv|torrent)(\?|#|$)/i;var out=[],seen={};var as=document.querySelectorAll('a[href]');for(var i=0;i<as.length&&out.length<80;i++){var h=as[i].href||'';if(!h||h.indexOf('http')!==0||seen[h])continue;var m=h.match(re);if(!m)continue;seen[h]=1;var seg=h.split('?')[0].split('#')[0].split('/').pop()||'';var txt=(as[i].download||as[i].innerText||seg).trim().slice(0,80);out.push({u:h,n:txt||seg,e:m[1].toUpperCase()});}return JSON.stringify(out);}catch(e){return '[]';}})()''').then((raw) {
          if (!mounted || raw.length < 3) return;
          try {
            var decoded = jsonDecode(raw);
            if (decoded is String) decoded = jsonDecode(decoded);
            if (decoded is List && decoded.isNotEmpty) {
              final parsed = <({String url, String name, String ext})>[];
              for (final e in decoded) {
                if (e is Map) {
                  final u = (e['u'] ?? '').toString();
                  final n = (e['n'] ?? '').toString();
                  final ext = (e['e'] ?? '').toString();
                  if (u.startsWith('http')) parsed.add((url: u, name: n.isNotEmpty ? n : u.split('/').last, ext: ext));
                }
              }
              if (parsed.isNotEmpty && mounted) {
                setState(() {
                  _pageFiles = parsed;
                  if (_selectedFileUrls.isEmpty) {
                    _selectedFileUrls.addAll(parsed.map((f) => f.url));
                  }
                });
              }
            }
          } catch (_) {}
        }).catchError((_) {}));
      }
      if (mounted && !forceRefresh) {
        final prefH = SiteQualityPrefs.effectiveHeight(widget.tab.url);
        if ((widget.ctrl.alwaysBestQuality || prefH > 0) && _choices.isNotEmpty) {
          final vids = _choices.where((c) => !c.isAudioOnly).toList();
          if (prefH > 0 && vids.isNotEmpty) {
            final exact = vids.where((c) => c.height == prefH).toList();
            if (exact.isNotEmpty) {
              _startChoice(exact.first);
              return;
            }
          }
          if (widget.ctrl.alwaysBestQuality) {
            final best = vids.isNotEmpty ? vids.first : _choices.first;
            _startChoice(best);
          }
        }
      }
    } catch (_) {
      if (mounted) {
        setState(() {
          _loading = false;
          _resolveError = 'Could not inspect media streams on this page.';
        });
      }
    } finally {
      _resolving = false;
    }
  }

  void _startChoice(MediaQualityChoice c) {
    AurexHaptics.tap();
    _closeSheet();
    final baseTitle = _resolvedTitle.isNotEmpty ? _resolvedTitle : VideoPageEngine.cleanTitle(widget.tab.displayTitle);
    final effAudioUrl = (!c.isAudioOnly && _selectedAudioUrl != null && c.audioTracks.any((t) => t.url == _selectedAudioUrl))
        ? _selectedAudioUrl!
        : c.audioUrl;
    widget.ctrl.downloads.startDownload(
      url: c.url,
      title: baseTitle,
      qualityLabel: c.label,
      userAgent: c.ua,
      referer: c.referer.isNotEmpty ? c.referer : widget.tab.url,
      origin: c.origin,
      sourcePageUrl: _resolvedPageUrl.isNotEmpty ? _resolvedPageUrl : widget.tab.url,
      cookie: c.cookie,
      isHls: c.isHls,
      isDash: c.isDash,
      isAudioOnly: c.isAudioOnly,
      dashVideoRepId: c.dashVideoRepId,
      dashAudioRepId: c.dashAudioRepId,
      inlinePlaylist: c.inlinePlaylist,
      audioUrl: effAudioUrl,
      estBytes: c.estBytes,
      thumbnailUrl: _resolvedThumbUrl,
    );
    final sub = _selectedSubtitle;
    if (!c.isAudioOnly && sub != null && sub.url.startsWith('http')) {
      final subLower = sub.url.toLowerCase();
      widget.ctrl.downloads.startDownload(
        url: sub.url,
        title: '$baseTitle (${sub.label})',
        qualityLabel: 'SUB',
        userAgent: c.ua,
        referer: c.referer.isNotEmpty ? c.referer : widget.tab.url,
        origin: c.origin,
        sourcePageUrl: _resolvedPageUrl.isNotEmpty ? _resolvedPageUrl : widget.tab.url,
        cookie: c.cookie,
        isHls: subLower.contains('.m3u8'),
      );
    }
    widget.ctrl.notify('${widget.ctrl.t('Download started')} · ${c.label}');
  }

  Future<void> _playAndRescan() async {
    if (_loading) return;
    AurexHaptics.tick();
    final wv = widget.ctrl.webControllers[widget.tab.id];
    setState(() {
      _loading = true;
      _resolveError = null;
    });
    if (wv != null) {
      unawaited(wv.mediaControl('play'));
      await Future<void>.delayed(const Duration(milliseconds: 1400));
    }
    if (!mounted) return;
    await _resolve(forceRefresh: true);
  }

  Widget _buildCompactHeader(BrowserController ctrl, AurexPalette p, Color accent, AppleIconData modeIcon) {
    final title = _resolvedTitle.isNotEmpty ? _resolvedTitle : widget.tab.displayTitle;
    final badge = Container(
      width: 28,
      height: 28,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        color: accent.withAlpha(p.dark ? 42 : 24),
        border: Border.all(color: accent.withAlpha(p.dark ? 85 : 58), width: 0.55),
      ),
      alignment: Alignment.center,
      child: AppleIcon(
        modeIcon,
        size: 13.5,
        color: p.dark ? Color.lerp(accent, Colors.white, 0.30)! : accent,
      ),
    );

    return Row(
      crossAxisAlignment: CrossAxisAlignment.center,
      children: [
        _resolvedThumbUrl.isNotEmpty
            ? Container(
                width: 44,
                height: 28,
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(8),
                  border: Border.all(
                    color: p.dark ? Colors.white.withAlpha(24) : Colors.black.withAlpha(14),
                    width: 0.5,
                  ),
                ),
                clipBehavior: Clip.antiAlias,
                child: Image.network(
                  _resolvedThumbUrl,
                  fit: BoxFit.cover,
                  cacheWidth: 144,
                  errorBuilder: (_, __, ___) => badge,
                ),
              )
            : badge,
        const SizedBox(width: 9),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                ctrl.t('Download'),
                style: TextStyle(
                  color: p.textPrimary,
                  fontSize: 13.5,
                  fontWeight: FontWeight.w700,
                  letterSpacing: -0.2,
                  height: 1.15,
                ),
                maxLines: 1,
              ),
              if (title.isNotEmpty) ...[
                const SizedBox(height: 1),
                Text(
                  title,
                  style: TextStyle(color: p.textSecondary, fontSize: 10.5, height: 1.2),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ],
            ],
          ),
        ),
        const SizedBox(width: 6),
        GlowPress(
          onTap: () {
            AurexHaptics.tick();
            _closeSheet();
          },
          radius: 99,
          child: Container(
            width: 24,
            height: 24,
            decoration: BoxDecoration(
              shape: BoxShape.circle,
              color: p.dark ? Colors.white.withAlpha(18) : Colors.black.withAlpha(10),
            ),
            alignment: Alignment.center,
            child: AppleIcon(AppleIcons.close, size: 11.5, color: p.textSecondary),
          ),
        ),
      ],
    );
  }

  Widget _buildPillTabs(List<({int id, String label, int count})> tabs, int selectedIdx, AurexPalette p) {
    return Container(
      height: 30,
      padding: const EdgeInsets.all(2.5),
      decoration: BoxDecoration(
        color: p.dark ? Colors.white.withAlpha(12) : Colors.black.withAlpha(8),
        borderRadius: BorderRadius.circular(999),
      ),
      child: Row(
        children: [
          for (var i = 0; i < tabs.length; i++)
            Expanded(
              child: GestureDetector(
                behavior: HitTestBehavior.opaque,
                onTap: () {
                  if (_tabMode == tabs[i].id) return;
                  AurexHaptics.tick();
                  setState(() => _tabMode = tabs[i].id);
                },
                child: AnimatedContainer(
                  duration: const Duration(milliseconds: 170),
                  curve: AurexMotion.easeApple,
                  alignment: Alignment.center,
                  padding: const EdgeInsets.symmetric(horizontal: 4),
                  decoration: BoxDecoration(
                    color: i == selectedIdx
                        ? (p.dark ? Colors.white.withAlpha(28) : Colors.white)
                        : Colors.transparent,
                    borderRadius: BorderRadius.circular(999),
                    boxShadow: i == selectedIdx && !p.dark
                        ? [
                            BoxShadow(
                              color: Colors.black.withAlpha(18),
                              blurRadius: 4,
                              offset: const Offset(0, 1),
                            ),
                          ]
                        : null,
                  ),
                  child: Text.rich(
                    TextSpan(
                      children: [
                        TextSpan(
                          text: tabs[i].label,
                          style: TextStyle(
                            color: i == selectedIdx ? p.textPrimary : p.textSecondary,
                            fontSize: 11,
                            fontWeight: i == selectedIdx ? FontWeight.w600 : FontWeight.w500,
                            letterSpacing: -0.1,
                          ),
                        ),
                        if (tabs[i].count > 0)
                          TextSpan(
                            text: ' ${tabs[i].count}',
                            style: TextStyle(
                              color: i == selectedIdx ? p.textSecondary : p.textTertiary,
                              fontSize: 10,
                              fontWeight: FontWeight.w500,
                              fontFeatures: const [FontFeature.tabularFigures()],
                            ),
                          ),
                      ],
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
              ),
            ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    final accent = ctrl.accentColor;
    final reduced = MediaQuery.disableAnimationsOf(context) || AurexPerfTier.instance.reducedMotion;
    final videos = _choices.where((c) => !c.isAudioOnly).toList();
    final audios = _choices.where((c) => c.isAudioOnly).toList();
    final images = _pageImages;
    final effUrl = _resolvedPageUrl.isNotEmpty ? _resolvedPageUrl : widget.tab.url;
    final isVideoPage = SocialMediaExtractor.isSupportedVideoPage(effUrl) ||
        widget.tab.detectedStreams.isNotEmpty ||
        widget.tab.ytCapturedStreams.isNotEmpty ||
        widget.tab.mediaState.hasActiveMedia;
    final tabs = <({int id, String label, int count})>[
      if (videos.isNotEmpty || isVideoPage) (id: 0, label: ctrl.t('Video'), count: videos.length),
      if (audios.isNotEmpty) (id: 1, label: ctrl.t('Audio'), count: audios.length),
      if (images.isNotEmpty) (id: 2, label: 'Images', count: images.length),
      if (_pageFiles.isNotEmpty) (id: 3, label: 'Files', count: _pageFiles.length),
    ];
    final activeTabPos = tabs.indexWhere((t) => t.id == _tabMode);
    final effectiveMode = tabs.isEmpty ? 0 : (activeTabPos >= 0 ? _tabMode : tabs.first.id);
    final selectedTabIdx = activeTabPos >= 0 ? activeTabPos : 0;

    final modeIcon = effectiveMode == 1
        ? AppleIcons.musicNote
        : (effectiveMode == 2
            ? AppleIcons.image
            : (effectiveMode == 3 ? AppleIcons.folderZip : AppleIcons.download));

    final tileFill = p.dark ? Colors.white.withAlpha(13) : Colors.black.withAlpha(7);
    final tileBorder = p.dark ? Colors.white.withAlpha(18) : Colors.black.withAlpha(10);
    final dividerColor = p.dark ? Colors.white.withAlpha(20) : Colors.black.withAlpha(14);

    Widget buildTabBody() {
      if (effectiveMode == 0) {
        if (videos.isEmpty) {
          return Padding(
            key: const ValueKey('mq_vid_empty'),
            padding: const EdgeInsets.symmetric(vertical: 10),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Text(
                  _resolveError ?? 'Play the video briefly to detect streams.',
                  style: TextStyle(color: p.textSecondary, fontSize: 11.5, height: 1.35),
                  textAlign: TextAlign.center,
                ),
                const SizedBox(height: 10),
                Row(
                  children: [
                    Expanded(
                      child: GlassPrimaryButton(
                        text: 'Play & Detect',
                        icon: AppleIcons.playArrow,
                        accentColor: accent,
                        onTap: _playAndRescan,
                      ),
                    ),
                  ],
                ),
              ],
            ),
          );
        }
        final rest = videos.skip(1).toList();
        final audioTracks = videos.firstWhere((v) => v.audioTracks.length > 1, orElse: () => videos.first).audioTracks;
        final subtitleTracks = videos.firstWhere((v) => v.subtitleTracks.isNotEmpty, orElse: () => videos.first).subtitleTracks;
        final activeAudioUrl = _selectedAudioUrl ??
            (audioTracks.isNotEmpty
                ? audioTracks.firstWhere((t) => t.isDefault, orElse: () => audioTracks.first).url
                : null);
        return ConstrainedBox(
          key: ValueKey('mq_vid_${videos.length}'),
          constraints: BoxConstraints(maxHeight: (audioTracks.length > 1 || subtitleTracks.isNotEmpty) ? 268 : 226),
          child: SingleChildScrollView(
            physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (audioTracks.length > 1) ...[
                  SizedBox(
                    height: 26,
                    child: ListView.separated(
                      scrollDirection: Axis.horizontal,
                      itemCount: audioTracks.length,
                      separatorBuilder: (_, __) => const SizedBox(width: 5),
                      itemBuilder: (_, idx) {
                        final t = audioTracks[idx];
                        final sel = t.url == activeAudioUrl;
                        return GlowPress(
                          onTap: () {
                            AurexHaptics.tick();
                            setState(() => _selectedAudioUrl = t.url);
                          },
                          radius: 99,
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 10),
                            alignment: Alignment.center,
                            decoration: BoxDecoration(
                              color: sel ? accent.withAlpha(p.dark ? 44 : 24) : tileFill,
                              borderRadius: BorderRadius.circular(99),
                              border: Border.all(
                                color: sel ? accent.withAlpha(p.dark ? 110 : 75) : tileBorder,
                                width: 0.6,
                              ),
                            ),
                            child: Text(
                              t.label,
                              style: TextStyle(
                                color: sel ? (p.dark ? Color.lerp(accent, Colors.white, 0.30)! : accent) : p.textSecondary,
                                fontSize: 10.5,
                                fontWeight: sel ? FontWeight.w600 : FontWeight.w500,
                              ),
                            ),
                          ),
                        );
                      },
                    ),
                  ),
                  const SizedBox(height: 6),
                ],
                if (subtitleTracks.isNotEmpty) ...[
                  SizedBox(
                    height: 26,
                    child: ListView.separated(
                      scrollDirection: Axis.horizontal,
                      itemCount: subtitleTracks.length + 1,
                      separatorBuilder: (_, __) => const SizedBox(width: 5),
                      itemBuilder: (_, idx) {
                        final isOff = idx == 0;
                        final t = isOff ? null : subtitleTracks[idx - 1];
                        final sel = isOff ? _selectedSubtitle == null : _selectedSubtitle?.url == t?.url;
                        return GlowPress(
                          onTap: () {
                            AurexHaptics.tick();
                            setState(() => _selectedSubtitle = t);
                          },
                          radius: 99,
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 9),
                            alignment: Alignment.center,
                            decoration: BoxDecoration(
                              color: sel ? accent.withAlpha(p.dark ? 44 : 24) : tileFill,
                              borderRadius: BorderRadius.circular(99),
                              border: Border.all(
                                color: sel ? accent.withAlpha(p.dark ? 110 : 75) : tileBorder,
                                width: 0.6,
                              ),
                            ),
                            child: Text(
                              isOff ? 'CC: Off' : 'CC: ${t!.label}',
                              style: TextStyle(
                                color: sel ? (p.dark ? Color.lerp(accent, Colors.white, 0.30)! : accent) : p.textSecondary,
                                fontSize: 10.5,
                                fontWeight: sel ? FontWeight.w600 : FontWeight.w500,
                              ),
                            ),
                          ),
                        );
                      },
                    ),
                  ),
                  const SizedBox(height: 6),
                ],
                _StaggerIn(
                  index: 0,
                  child: _HeroQualityCard(
                    o: videos.first,
                    accent: accent,
                    onPick: () => _startChoice(videos.first),
                  ),
                ),
                if (rest.isNotEmpty) ...[
                  const SizedBox(height: 6),
                  for (var row = 0; row < rest.length; row += 2) ...[
                    if (row > 0) const SizedBox(height: 6),
                    _StaggerIn(
                      index: 1 + (row ~/ 2),
                      child: Row(
                        children: [
                          Expanded(
                            child: _QualityGridChip(
                              o: rest[row],
                              accent: accent,
                              onPick: () => _startChoice(rest[row]),
                            ),
                          ),
                          const SizedBox(width: 6),
                          if (row + 1 < rest.length)
                            Expanded(
                              child: _QualityGridChip(
                                o: rest[row + 1],
                                accent: accent,
                                onPick: () => _startChoice(rest[row + 1]),
                              ),
                            )
                          else
                            const Expanded(child: SizedBox.shrink()),
                        ],
                      ),
                    ),
                  ],
                ],
              ],
            ),
          ),
        );
      }
      if (effectiveMode == 1) {
        return ConstrainedBox(
          key: ValueKey('mq_aud_${audios.length}'),
          constraints: const BoxConstraints(maxHeight: 226),
          child: ListView.separated(
            shrinkWrap: true,
            physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
            itemCount: audios.length,
            separatorBuilder: (_, __) => const SizedBox(height: 6),
            itemBuilder: (_, idx) => _StaggerIn(
              index: idx,
              child: _AudioQualityCard(
                o: audios[idx],
                accent: accent,
                isBest: idx == 0 && audios.length > 1,
                onPick: () => _startChoice(audios[idx]),
              ),
            ),
          ),
        );
      }
      if (effectiveMode == 3) {
        final selCount = _pageFiles.where((f) => _selectedFileUrls.contains(f.url)).length;
        final allSel = selCount == _pageFiles.length && _pageFiles.isNotEmpty;
        return ConstrainedBox(
          key: ValueKey('mq_files_${_pageFiles.length}'),
          constraints: const BoxConstraints(maxHeight: 226),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Row(
                children: [
                  GlowPress(
                    onTap: () {
                      AurexHaptics.tick();
                      setState(() {
                        if (allSel) {
                          _selectedFileUrls.clear();
                        } else {
                          _selectedFileUrls.addAll(_pageFiles.map((f) => f.url));
                        }
                      });
                    },
                    radius: 8,
                    child: Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
                      child: Text(
                        allSel ? 'Clear all' : 'Select all',
                        style: TextStyle(color: p.textSecondary, fontSize: 11.5, fontWeight: FontWeight.w600),
                      ),
                    ),
                  ),
                  const Spacer(),
                  GlowPress(
                    onTap: selCount == 0
                        ? null
                        : () {
                            AurexHaptics.tap();
                            final picked = _pageFiles.where((f) => _selectedFileUrls.contains(f.url)).toList();
                            _closeSheet();
                            for (final f in picked) {
                              unawaited(ctrl.downloads.startDownload(
                                url: f.url,
                                title: f.name,
                                referer: widget.tab.url,
                                sourcePageUrl: widget.tab.url,
                              ));
                            }
                            ctrl.notify('Queued ${picked.length} file${picked.length == 1 ? '' : 's'}');
                          },
                    radius: 99,
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 5),
                      decoration: BoxDecoration(
                        color: selCount > 0 ? accent : tileFill,
                        borderRadius: BorderRadius.circular(99),
                      ),
                      child: Text(
                        'Download ($selCount)',
                        style: TextStyle(
                          color: selCount > 0 ? Colors.white : p.textTertiary,
                          fontSize: 11,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 6),
              Flexible(
                child: ListView.separated(
                  shrinkWrap: true,
                  physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                  itemCount: _pageFiles.length,
                  separatorBuilder: (_, __) => const SizedBox(height: 5),
                  itemBuilder: (_, idx) {
                    final f = _pageFiles[idx];
                    final sel = _selectedFileUrls.contains(f.url);
                    return GlowPress(
                      onTap: () {
                        AurexHaptics.tick();
                        setState(() {
                          if (sel) {
                            _selectedFileUrls.remove(f.url);
                          } else {
                            _selectedFileUrls.add(f.url);
                          }
                        });
                      },
                      radius: 12,
                      child: Container(
                        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                        decoration: BoxDecoration(
                          color: sel ? accent.withAlpha(p.dark ? 40 : 22) : tileFill,
                          borderRadius: BorderRadius.circular(12),
                          border: Border.all(
                            color: sel ? accent.withAlpha(p.dark ? 110 : 75) : tileBorder,
                            width: 0.6,
                          ),
                        ),
                        child: Row(
                          children: [
                            Container(
                              padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                              decoration: BoxDecoration(
                                color: accent.withAlpha(p.dark ? 38 : 22),
                                borderRadius: BorderRadius.circular(6),
                              ),
                              child: Text(
                                f.ext,
                                style: TextStyle(
                                  color: p.dark ? Color.lerp(accent, Colors.white, 0.30)! : accent,
                                  fontSize: 9.5,
                                  fontWeight: FontWeight.w700,
                                ),
                              ),
                            ),
                            const SizedBox(width: 8),
                            Expanded(
                              child: Text(
                                f.name,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(color: p.textPrimary, fontSize: 12, fontWeight: FontWeight.w500),
                              ),
                            ),
                            const SizedBox(width: 6),
                            AppleIcon(
                              sel ? AppleIcons.check : AppleIcons.download,
                              size: 14,
                              color: sel ? (p.dark ? Color.lerp(accent, Colors.white, 0.30)! : accent) : p.textTertiary,
                            ),
                          ],
                        ),
                      ),
                    );
                  },
                ),
              ),
            ],
          ),
        );
      }
      return ConstrainedBox(
        key: ValueKey('mq_img_${images.length}'),
        constraints: const BoxConstraints(maxHeight: 226),
        child: SingleChildScrollView(
          physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  for (int r = 0; r < (images.length > 6 ? 6 : images.length); r += 3) ...[
                    if (r > 0) const SizedBox(height: 6),
                    Row(
                      children: [
                        for (int c = 0; c < 3; c++) ...[
                          if (c > 0) const SizedBox(width: 6),
                          Expanded(
                            child: r + c >= (images.length > 6 ? 6 : images.length)
                                ? const SizedBox.shrink()
                                : AspectRatio(
                                    aspectRatio: 1.0,
                                    child: GlowPress(
                                      onTap: () async {
                                        final im = images[r + c];
                                        _closeSheet();
                                        await ImageExtractor.batchDownloadImages(
                                          ctrl.downloads,
                                          [im],
                                          pageTitle: _resolvedTitle.isNotEmpty ? _resolvedTitle : widget.tab.displayTitle,
                                        );
                                        ctrl.notify('Downloading image…');
                                      },
                                      radius: 10,
                                      child: Container(
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(10),
                                          border: Border.all(color: tileBorder, width: 0.5),
                                        ),
                                        clipBehavior: Clip.antiAlias,
                                        child: CachedPageImageView(item: images[r + c], fit: BoxFit.cover),
                                      ),
                                    ),
                                  ),
                          ),
                        ],
                      ],
                    ),
                  ],
                ],
              ),
              const SizedBox(height: 8),
              GlowPress(
                onTap: () {
                  AurexHaptics.tick();
                  _closeSheet();
                  Navigator.push(
                    context,
                    AurexPageRoute.push(PageImageGallerySheet(ctrl: ctrl, tab: widget.tab, initialImages: images)),
                  );
                },
                radius: 12,
                child: Container(
                  width: double.infinity,
                  padding: const EdgeInsets.symmetric(vertical: 8),
                  decoration: BoxDecoration(
                    color: tileFill,
                    borderRadius: BorderRadius.circular(12),
                    border: Border.all(color: tileBorder, width: 0.55),
                  ),
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      AppleIcon(AppleIcons.image, size: 13.5, color: p.textSecondary),
                      const SizedBox(width: 6),
                      Text(
                        'Open Gallery (${images.length})',
                        style: TextStyle(color: p.textPrimary, fontSize: 12, fontWeight: FontWeight.w600),
                      ),
                    ],
                  ),
                ),
              ),
            ],
          ),
        ),
      );
    }

    final Widget stateBody = _loading
        ? Padding(
            key: const ValueKey('mq_loading'),
            padding: const EdgeInsets.symmetric(vertical: 20),
            child: Center(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  SizedBox(
                    width: 20,
                    height: 20,
                    child: CircularProgressIndicator(color: accent, strokeWidth: 2.2),
                  ),
                  const SizedBox(height: 8),
                  Text(
                    ctrl.t('Finding best qualities…'),
                    style: TextStyle(color: p.textSecondary, fontSize: 11.5, fontWeight: FontWeight.w500),
                  ),
                ],
              ),
            ),
          )
        : (_choices.isEmpty && images.isEmpty)
            ? Padding(
                key: const ValueKey('mq_empty'),
                padding: const EdgeInsets.symmetric(vertical: 12),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      _resolveError ?? 'Play the video first to detect its stream.',
                      style: TextStyle(color: p.textSecondary, fontSize: 11.5, height: 1.35),
                      textAlign: TextAlign.center,
                    ),
                    const SizedBox(height: 10),
                    GlassPillButton(
                      text: 'Retry',
                      icon: AppleIcons.refresh,
                      accent: true,
                      accentColor: accent,
                      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 7),
                      onTap: () => _resolve(forceRefresh: true),
                    ),
                  ],
                ),
              )
            : Column(
                key: const ValueKey('mq_ready'),
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  if (tabs.length >= 2) ...[
                    _buildPillTabs(tabs, selectedTabIdx, p),
                    const SizedBox(height: 8),
                  ],
                  AnimatedSwitcher(
                    duration: reduced ? Duration.zero : const Duration(milliseconds: 160),
                    reverseDuration: reduced ? Duration.zero : const Duration(milliseconds: 100),
                    switchInCurve: AurexMotion.easeApple,
                    switchOutCurve: AurexMotion.easeExit,
                    transitionBuilder: (child, anim) => FadeTransition(
                      opacity: anim,
                      child: ScaleTransition(
                        scale: Tween<double>(begin: 0.97, end: 1.0).animate(anim),
                        child: child,
                      ),
                    ),
                    child: buildTabBody(),
                  ),
                  if (effectiveMode != 2 && _choices.isNotEmpty) ...[
                    const SizedBox(height: 8),
                    Container(height: 0.5, color: dividerColor),
                    const SizedBox(height: 6),
                    Row(
                      children: [
                        Expanded(
                          child: Text(
                            'Always best',
                            style: TextStyle(
                              color: ctrl.alwaysBestQuality ? p.textPrimary : p.textSecondary,
                              fontSize: 12,
                              fontWeight: FontWeight.w500,
                            ),
                            maxLines: 1,
                          ),
                        ),
                        Transform.scale(
                          scale: 0.78,
                          alignment: Alignment.centerRight,
                          child: GlassToggle(
                            value: ctrl.alwaysBestQuality,
                            onChanged: (next) {
                              ctrl.alwaysBestQuality = next;
                              ctrl.saveSettings();
                              setState(() {});
                            },
                          ),
                        ),
                      ],
                    ),
                  ],
                ],
              );

    final content = Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        _buildCompactHeader(ctrl, p, accent, modeIcon),
        const SizedBox(height: 8),
        AnimatedSize(
          duration: reduced ? Duration.zero : const Duration(milliseconds: 180),
          curve: AurexMotion.easeApple,
          alignment: Alignment.topCenter,
          child: AnimatedSwitcher(
            duration: reduced ? Duration.zero : const Duration(milliseconds: 170),
            switchInCurve: AurexMotion.easeApple,
            switchOutCurve: AurexMotion.easeExit,
            child: stateBody,
          ),
        ),
      ],
    );

    if (widget.asPopover) {
      return Padding(
        padding: const EdgeInsets.symmetric(horizontal: 12),
        child: content,
      );
    }

    return SafeArea(
      child: Align(
        alignment: Alignment.bottomRight,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 272),
            child: GlassSurface(
              radius: kHeroRadius,
              variant: GlassVariant.liquid,
              padding: const EdgeInsets.fromLTRB(12, 10, 12, 10),
              child: content,
            ),
          ),
        ),
      ),
    );
  }
}

class _StaggerIn extends StatelessWidget {
  final int index;
  final Widget child;
  const _StaggerIn({required this.index, required this.child});

  @override
  Widget build(BuildContext context) => child;
}

class _QualityMicroPill extends StatelessWidget {
  final String label;
  final Color tint;
  final bool filled;

  const _QualityMicroPill({required this.label, required this.tint, this.filled = false});

  @override
  Widget build(BuildContext context) {
    final dark = AurexPalette.of(context).dark;
    final bg = filled ? tint : tint.withAlpha(dark ? 38 : 22);
    final fg = filled ? Colors.white : (dark ? Color.lerp(tint, Colors.white, 0.30)! : tint);
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 5.5, vertical: 1.5),
      decoration: BoxDecoration(
        color: bg,
        borderRadius: BorderRadius.circular(99),
      ),
      child: Text(
        label,
        style: TextStyle(
          color: fg,
          fontSize: 8.5,
          fontWeight: FontWeight.w800,
          letterSpacing: 0.25,
          fontFeatures: const [FontFeature.tabularFigures()],
        ),
        maxLines: 1,
      ),
    );
  }
}

({
  String container,
  String sizeText,
}) _parseChoiceBadges(MediaQualityChoice o) {
  final det = o.detail;
  final detUp = det.toUpperCase();
  final container = o.isHls
      ? 'HLS'
      : (o.isDash ? 'DASH' : (detUp.contains('WEBM') ? 'WebM' : (detUp.contains('MP4') || !o.isAudioOnly ? 'MP4' : 'M4A')));
  final isApprox = det.contains('~') || o.isHls || o.isDash;
  final sizeText = o.estBytes > 0 ? '${isApprox ? '~' : ''}${formatBytes(o.estBytes)}' : '';
  return (container: container, sizeText: sizeText);
}

class _HeroQualityCard extends StatelessWidget {
  final MediaQualityChoice o;
  final Color accent;
  final VoidCallback onPick;
  const _HeroQualityCard({required this.o, required this.accent, required this.onPick});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final dark = p.dark;
    final info = _parseChoiceBadges(o);
    final tier = qualityTierTagFor(o.label);
    final subLine = [
      if (tier.isNotEmpty) tier,
      if (info.sizeText.isNotEmpty) info.sizeText else info.container,
    ].join(' · ');

    return GlowPress(
      onTap: onPick,
      radius: 14,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 9),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(14),
          color: accent.withAlpha(dark ? 42 : 22),
          border: Border.all(color: accent.withAlpha(dark ? 105 : 75), width: 0.65),
        ),
        child: Row(
          children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Row(
                    children: [
                      Flexible(
                        child: Text(
                          MediaToolsEngine.playerText(o.label),
                          style: TextStyle(
                            color: p.textPrimary,
                            fontSize: 15,
                            fontWeight: FontWeight.w700,
                            letterSpacing: -0.25,
                            height: 1.15,
                          ),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                      ),
                      const SizedBox(width: 6),
                      _QualityMicroPill(label: 'BEST', tint: accent, filled: true),
                    ],
                  ),
                  const SizedBox(height: 2.5),
                  Text(
                    subLine,
                    style: TextStyle(
                      color: p.textSecondary,
                      fontSize: 11,
                      fontWeight: FontWeight.w500,
                      fontFeatures: const [FontFeature.tabularFigures()],
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ],
              ),
            ),
            const SizedBox(width: 8),
            Container(
              width: 28,
              height: 28,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: accent,
              ),
              alignment: Alignment.center,
              child: const AppleIcon(AppleIcons.download, size: 14, color: Colors.white),
            ),
          ],
        ),
      ),
    );
  }
}

class _QualityGridChip extends StatelessWidget {
  final MediaQualityChoice o;
  final Color accent;
  final VoidCallback onPick;
  const _QualityGridChip({required this.o, required this.accent, required this.onPick});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final info = _parseChoiceBadges(o);
    final tier = qualityTierTagFor(o.label);
    final tierShort = tier.isNotEmpty ? tier.split(' ').first : '';
    final isHiRes = tierShort == 'HD' || tierShort == '4K' || tierShort == '2K' || tierShort == '8K';
    final bottomText = info.sizeText.isNotEmpty ? info.sizeText : info.container;

    return GlowPress(
      onTap: onPick,
      radius: 12,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7.5),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(12),
          color: p.dark ? Colors.white.withAlpha(13) : Colors.black.withAlpha(7),
          border: Border.all(
            color: p.dark ? Colors.white.withAlpha(18) : Colors.black.withAlpha(10),
            width: 0.55,
          ),
        ),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          mainAxisSize: MainAxisSize.min,
          children: [
            Row(
              children: [
                Expanded(
                  child: Text(
                    MediaToolsEngine.playerText(o.label),
                    style: TextStyle(
                      color: p.textPrimary,
                      fontSize: 13,
                      fontWeight: FontWeight.w600,
                      letterSpacing: -0.15,
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
                if (tierShort.isNotEmpty) ...[
                  const SizedBox(width: 4),
                  Text(
                    tierShort,
                    style: TextStyle(
                      color: isHiRes
                          ? (p.dark ? Color.lerp(accent, Colors.white, 0.28)! : accent)
                          : p.textTertiary,
                      fontSize: 9.5,
                      fontWeight: FontWeight.w700,
                    ),
                  ),
                ],
              ],
            ),
            const SizedBox(height: 2),
            Text(
              bottomText,
              style: TextStyle(
                color: p.textSecondary,
                fontSize: 10.5,
                fontWeight: FontWeight.w500,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
            ),
          ],
        ),
      ),
    );
  }
}

class _AudioQualityCard extends StatelessWidget {
  final MediaQualityChoice o;
  final Color accent;
  final bool isBest;
  final VoidCallback onPick;
  const _AudioQualityCard({
    required this.o,
    required this.accent,
    this.isBest = false,
    required this.onPick,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final dark = p.dark;
    final accentFg = dark ? Color.lerp(accent, Colors.white, 0.30)! : accent;
    final info = _parseChoiceBadges(o);
    final sizeLabel = info.sizeText.isNotEmpty ? info.sizeText : info.container;

    return GlowPress(
      onTap: onPick,
      radius: 12,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8.5),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(12),
          color: isBest
              ? accent.withAlpha(dark ? 42 : 22)
              : (dark ? Colors.white.withAlpha(13) : Colors.black.withAlpha(7)),
          border: Border.all(
            color: isBest
                ? accent.withAlpha(dark ? 105 : 75)
                : (dark ? Colors.white.withAlpha(18) : Colors.black.withAlpha(10)),
            width: isBest ? 0.65 : 0.55,
          ),
        ),
        child: Row(
          children: [
            Container(
              width: 28,
              height: 28,
              decoration: BoxDecoration(
                shape: BoxShape.circle,
                color: isBest
                    ? accent
                    : (dark ? Colors.white.withAlpha(16) : Colors.black.withAlpha(9)),
              ),
              alignment: Alignment.center,
              child: AppleIcon(
                AppleIcons.musicNote,
                size: 13.5,
                color: isBest ? Colors.white : p.textSecondary,
              ),
            ),
            const SizedBox(width: 9),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Row(
                    children: [
                      Flexible(
                        child: Text(
                          MediaToolsEngine.playerText(o.label),
                          style: TextStyle(
                            color: p.textPrimary,
                            fontSize: 13,
                            fontWeight: FontWeight.w600,
                            letterSpacing: -0.15,
                          ),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                      ),
                      if (isBest) ...[
                        const SizedBox(width: 5),
                        _QualityMicroPill(label: 'BEST', tint: accent, filled: true),
                      ],
                    ],
                  ),
                  const SizedBox(height: 1.5),
                  Text(
                    o.detail.isNotEmpty ? o.detail : 'M4A audio',
                    style: TextStyle(
                      color: p.textSecondary,
                      fontSize: 10.5,
                      fontFeatures: const [FontFeature.tabularFigures()],
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ],
              ),
            ),
            const SizedBox(width: 6),
            Text(
              sizeLabel,
              style: TextStyle(
                color: isBest ? accentFg : p.textSecondary,
                fontSize: 10.5,
                fontWeight: FontWeight.w600,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
            ),
          ],
        ),
      ),
    );
  }
}
