part of '../browser_screen.dart';

class TabWebViewHost extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final void Function(LinkContextData data)? onLongPressLink;
  final bool pipMode;

  const TabWebViewHost({
    super.key,
    required this.ctrl,
    required this.tab,
    this.onLongPressLink,
    this.pipMode = false,
  });

  @override
  State<TabWebViewHost> createState() => _TabWebViewHostState();
}

class _TabWebViewHostState extends State<TabWebViewHost> {
  bool _lastArmed = false;
  DateTime? _lastRendererReloadAt;
  late final Map<String, Object?> _creationParams;
  late final Set<Factory<OneSequenceGestureRecognizer>> _gestureRecognizers;

  @override
  void initState() {
    super.initState();
    final ctrl = widget.ctrl;
    final tab = widget.tab;
    final h = hostOfUrl(tab.url);
    _creationParams = {
      'initialUrl': tab.url, 'adblock': ctrl.isAdblockForHost(h), 'popupGuard': ctrl.popupGuard,
      'stripTrackers': ctrl.stripTrackers, 'adultFilter': ctrl.adultFilter, 'httpsOnly': ctrl.httpsOnly,
      'desktop': ctrl.isDesktopFor(tab), 'uaPreset': ctrl.uaPresetFor(tab), 'customUa': ctrl.customUaFor(tab),
      'darkWeb': ctrl.isDarkWebFor(tab), 'darkConfigJson': ctrl.darkConfigJsonForTab(tab), 'darkBgColor': ctrl.darkBgArgbForTab(tab), 'incognito': tab.incognito,
      'videoDetect': ctrl.videoDetect, 'pullToRefresh': ctrl.pullToRefresh, 'autoHideToolbar': ctrl.overlayToolbar && ctrl.autoHideToolbar,
      'sitePopupAllowed': ctrl.isPopupAllowedForHost(h), 'hiddenSelectors': const <String>[],
      'useAurexPlayer': ctrl.useAurexPlayer, 'backgroundPlay': ctrl.backgroundPlay, 'websiteLang': ctrl.lang.effectiveWebTag, 'textZoom': ctrl.textZoomForTab(tab),
      'gpc': ctrl.gpcEnabled, 'dnt': ctrl.dnt, 'fingerprintShield': ctrl.fingerprintShield,
      'thirdPartyCookies': ctrl.thirdPartyCookies, 'openInApps': ctrl.openInApps, 'openInWebApps': ctrl.openInWebApps,
      'dynamicBootJs': ctrl.buildDynamicBootScriptFor(tab),
      'profileName': 'Default',
    };
    _gestureRecognizers = <Factory<OneSequenceGestureRecognizer>>{
      Factory<EagerGestureRecognizer>(() => EagerGestureRecognizer()),
    };
  }

  void _onPlatformViewCreated(int viewId) {
    final ctrl = widget.ctrl;
    final tab = widget.tab;
        late final AurexWebViewController wv;
        wv = AurexWebViewController(
          viewId,
          onPageStarted: (url, canBack, canForward) {
            tab.navGen++;
            if (url.isNotEmpty) tab.url = url;
            tab.canGoBack = canBack;
            tab.canGoForward = canForward;
            tab.progress = 0.1;
            tab.blockedOnTab = 0;
            tab.pageErrorMessage = null;
            tab.pageErrorCode = 0;
            tab.detectedStreams.clear();
      tab.ytCapturedStreams.clear();
            tab.subtitleUrls.clear();
            tab.skippedSbUuids.clear();
            tab.mediaState = PageMediaState.empty;
            if (ctrl.distractionSession?.tabId == tab.id) {
              ctrl.finishDistractionMode(silent: true);
            }
            ctrl.syncSiteProfileForTab(tab);
            ctrl.prefetchSponsorBlockIfYoutube(tab);
                    ctrl.scheduleMediaPrefetch(tab);
            if (tab.id == ctrl.focusedTab.id) {
              ctrl.syncActiveTabPipState(force: true);
              ctrl.loadProgressNotifier.value = 0.1;
              ctrl.toolbarRevision.value++;
            }
          },
          onPageFinished: (url, title, canBack, canForward) {
            if (url.isNotEmpty) tab.url = url;
            if (title.isNotEmpty && tab.pageErrorCode == 0 && tab.pageErrorMessage == null) {
              tab.title = title;
            }
            tab.canGoBack = canBack;
            tab.canGoForward = canForward;
            tab.progress = 1.0;
            final finGen = tab.navGen;
            final recordable = !tab.incognito && url.startsWith('http') && tab.pageErrorCode == 0 && tab.pageErrorMessage == null;
            if (recordable) {
              ctrl.recordHistory(url, tab.displayTitle);
            }
            if (url.startsWith('http') && tab.pageErrorCode == 0 && tab.pageErrorMessage == null) {
              Future<void>.delayed(const Duration(milliseconds: 420), () async {
                if (!mounted || tab.navGen != finGen || tab.isHome) return;
                if (tab.id == ctrl.focusedTab.id && (ModalRoute.of(context)?.isCurrent ?? true)) {
                  await ctrl.captureTabSnapshot(tab, allowSurfaceCopy: false, maxWidth: 540);
                  if (!mounted || tab.navGen != finGen) return;
                  final s = ctrl.tabSnapshotFor(tab.id);
                  if (s != null && s.isNotEmpty) {
                    unawaited(precacheImage(TabsZoomCardPayload.imageProviderFor(s), context).catchError((_) {}));
                  }
                }
              });
            }
            if (url.startsWith('http')) {
              final dCss = ctrl.distractions.cssFor(hostOfUrl(url), tab.incognito);
              if (dCss.isNotEmpty) {
                unawaited(wv.evaluateJs(DistractionJs.applyCssJs(dCss)));
              }
              final isYtVideo = (url.contains('youtube.com/watch') || url.contains('youtube.com/shorts/') || url.contains('youtu.be/'));
              if (isYtVideo) {
                ctrl.prefetchSponsorBlockIfYoutube(tab);
                Future<void>.delayed(const Duration(milliseconds: 650), () {
                  if (!mounted || tab.navGen != finGen || tab.isHome) return;
                  ctrl.prefetchSponsorBlockIfYoutube(tab, onlyIfMissing: true);
                });
                Future<void>.delayed(const Duration(milliseconds: 1800), () {
                  if (!mounted || tab.navGen != finGen || tab.isHome) return;
                  ctrl.prefetchSponsorBlockIfYoutube(tab, onlyIfMissing: true);
                });
              }
            }
            if (url.startsWith('http') && ctrl.autoDismissCookies) {
              Future<void>.delayed(const Duration(milliseconds: 1400), () {
                if (!mounted || tab.navGen != finGen || tab.isHome) return;
                unawaited(wv.evaluateJs(PrivacyScripts.cookieBannerAutoDismissJs));
              });
            }
            if (tab.id == ctrl.focusedTab.id) {
              ctrl.loadProgressNotifier.value = 1.0;
              ctrl.toolbarRevision.value++;
            }
          },
          onProgress: (prog) {
            ctrl.updateTabProgress(tab, prog);
          },
          onTitleChanged: (title) {
            if (tab.title == title) return;
            if (tab.pageErrorCode != 0 || tab.pageErrorMessage != null) return;
            tab.title = title;
            if (!tab.incognito && tab.url.startsWith('http')) {
              ctrl.updateHistoryTitle(tab.url, title);
            }
            if (tab.id == ctrl.focusedTab.id) ctrl.toolbarRevision.value++;
          },
          onBlockedCount: (count, category, domain, events) {
            ctrl.recordBlockedEvent(tab, count, category, domain, events: events);
          },
          onFindMatches: (cur, tot) {
            tab.findCurrent = cur;
            tab.findTotal = tot;
            ctrl.findMatchNotifier.value = (current: cur, total: tot);
          },
          onStreamDetected: (url, kind, sizeBytes, referer, origin, ua, cookie, inlinePlaylist) {
            ctrl.onStreamDetected(
              tab,
              DetectedStream(
                url: url,
                kind: kind,
                sizeBytes: sizeBytes,
                referer: referer,
                origin: origin,
                ua: ua,
                cookie: cookie,
                inlinePlaylist: inlinePlaylist,
              ),
            );
          },
          onDownloadRequested: (url, ua, disposition, mime, size) {
            unawaited(() async {
              var cookie = '';
              try {
                cookie = await NativeBridge.getCookies(url, incognito: tab.incognito);
                if (cookie.isEmpty && tab.url.startsWith('http')) {
                  final uHost = hostOfUrl(url);
                  final tHost = hostOfUrl(tab.url);
                  if (uHost.isNotEmpty && tHost.isNotEmpty && (uHost == tHost || uHost.endsWith('.$tHost') || tHost.endsWith('.$uHost'))) {
                    cookie = await NativeBridge.getCookies(tab.url, incognito: tab.incognito);
                  }
                }
              } catch (_) {}
              if (ctrl.tryConsumeRefreshCapture(url, cookie: cookie, referer: tab.url, userAgent: ua)) {
                return;
              }
              await ctrl.downloads.startDownload(
                url: url,
                disposition: disposition,
                fallbackTitle: tab.displayTitle,
                mime: mime,
                userAgent: ua,
                referer: tab.url,
                sourcePageUrl: tab.url,
                cookie: cookie,
                estBytes: size > 0 ? size : -1,
              );
              ctrl.notify('Download started');
            }());
          },
          onNewTabRequested: (url) {
            ctrl.openNewTab(url: url, incognito: tab.incognito, openerId: tab.id, openerHost: hostOfUrl(tab.url));
          },
          onToolbarVisibility: (visible) {
            ctrl.setToolbarVisibility(visible);
          },
          onScrollIdle: () {
            if (!mounted || tab.isHome) return;
            if (tab.id == ctrl.focusedTab.id &&
                !ctrl.inInlineWebPlayer &&
                !ctrl.inPipMode &&
                (ModalRoute.of(context)?.isCurrent ?? true)) {
              ctrl.scheduleIdleSnapshot(tab);
            }
          },
          onPullRefresh: (progress, armed, triggered) {
            if (triggered) {
              AurexHaptics.success();
            } else if (armed && !_lastArmed) {
              AurexHaptics.threshold();
            }
            _lastArmed = armed;
            ctrl.updatePullRefresh(progress, armed, triggered);
          },
          onLongPressContext: (url, imageUrl, title) {
            widget.onLongPressLink?.call(LinkContextData(
              tabId: tab.id,
              url: url,
              imageUrl: imageUrl,
              title: title,
            ));
          },
          onPopupBlocked: (host, url, kind) {
            if (kind == 'adult' || host == 'Adult content blocked') {
              ctrl.showAdultBlockedScreen(tab, host, url);
              return;
            }
            final isPopup = kind == 'popup';
            final label = host.isNotEmpty
                ? (isPopup ? 'Blocked popup · $host' : 'Blocked redirect · $host')
                : (isPopup ? 'Popup blocked' : 'Redirect blocked');
            final cleanUrl = url.trim();
            if (cleanUrl.startsWith('http://') || cleanUrl.startsWith('https://')) {
              ctrl.notifyBlockedPopup(
                label,
                actionLabel: 'Open',
                onAction: () {
                  unawaited(() async {
                    final nav = ctrl.webControllers[tab.id] ?? wv;
                    if (isPopup) {
                      await nav.allowRedirectUrl(cleanUrl, openHere: false);
                      ctrl.openNewTab(url: cleanUrl, incognito: tab.incognito, openerId: tab.id, openerHost: hostOfUrl(tab.url));
                    } else {
                      await nav.allowRedirectUrl(cleanUrl, openHere: true);
                    }
                  }());
                },
              );
            } else {
              ctrl.notifyBlockedPopup(label);
            }
          },
          onSslError: (host, url, reason) {
            ctrl.showSslWarning(tab, host, url, reason);
          },
          onJsDialog: (kind, title, message, defaultValue) {
            ctrl.showJsDialog(tab, kind, title, message, defaultValue);
          },
          onSitePermissionRequest: (host, kinds) {
            ctrl.handleIncomingSitePermission(tab, host, kinds);
          },
          onMediaState: (playing, hasVideo, currentTime, duration, rate, title, userInitiated, artist, artworkUrl) {
            ctrl.onPageMediaState(
              tab,
              PageMediaState(
                playing: playing,
                hasVideo: hasVideo,
                currentTimeSec: currentTime,
                durationSec: duration,
                rate: rate,
                title: title,
                artist: artist,
                artworkUrl: artworkUrl,
                userInitiated: userInitiated,
              ),
            );
          },
          onSubtitleDetected: (url) {
            ctrl.onSubtitleDetected(tab, url);
          },
          onPageIconDetected: (url, iconUrl) {
            unawaited(FaviconEngine.instance.ingestPageIconUrl(url, iconUrl));
          },
          onShotProgress: (pages, maxPages, coverage) {
            ctrl.onShotProgress(pages, maxPages, coverage);
          },
          onShotModeChanged: (manual) {
            ctrl.onShotModeChanged(manual);
          },
          onShotDone: (res) {
            ctrl.onShotDone(res);
          },
          onRendererRecovered: (crashed) {
            final now = DateTime.now();
            if (_lastRendererReloadAt != null &&
                now.difference(_lastRendererReloadAt!) < const Duration(seconds: 8)) {
              tab.pageErrorMessage = 'Page stopped responding. Tap Retry to reload.';
              tab.progress = 1.0;
              ctrl.notifyChanged();
              return;
            }
            _lastRendererReloadAt = now;
            ctrl.recoverTabRenderer(tab, crashed: crashed);
          },
          onPageError: (url, code, desc) {
            tab.pageErrorCode = code;
            tab.pageErrorMessage = desc.isNotEmpty ? desc : 'Check your internet connection and try again.';
            tab.progress = 1.0;
            ctrl.notifyChanged();
          },
          onUrlChanged: (url, title, canBack, canForward) {
            ctrl.onSpaUrlChanged(tab, url, title, canBack, canForward);
          },
          onFullscreenPlayerRequested: (_) {
            if (ctrl.useAurexPlayer) ctrl.openInlineWebPlayer(tab);
          },
          onPipVideoState: (state, width, height, audible, durationSec) {
            ctrl.onPipVideoState(
              tab,
              state,
              width: width,
              height: height,
              audible: audible,
              durationSec: durationSec,
            );
          },
          onSponsorSkip: (data) {
            ctrl.onJsSponsorSkipped(tab, data);
          },
          onWebStoreInstallRequest: (extId, title, iconUrl) {
            if (!mounted || extId.isEmpty) return;
            showWebStoreInstallDialog(
              context: context,
              ctrl: ctrl,
              tab: tab,
              extId: extId,
              title: title,
              iconUrl: iconUrl,
            );
          },
          onWebStoreRemoveRequest: (extId, title) {
            if (!mounted || extId.isEmpty) return;
            unawaited(() async {
              final label = title.isNotEmpty ? title : 'this extension';
              final ok = await showGlassConfirmDialog(
                context,
                title: 'Remove $label?',
                message: 'This extension and its saved data will be removed from Aurex.',
                confirmLabel: 'Remove',
                cancelLabel: 'Cancel',
                destructive: true,
              );
              if (!ok) return;
              await ctrl.extensions.remove(extId);
              unawaited(wv.evaluateJs('window.__axWebStoreSetState && window.__axWebStoreSetState("$extId", "available");'));
              ctrl.notify('Removed $label');
            }());
          },
          onCrxDownloadDetected: (url, filename, mime) {
            if (!mounted || url.isEmpty) return;
            showWebStoreInstallDialog(
              context: context,
              ctrl: ctrl,
              tab: tab,
              title: filename,
              crxUrl: url,
            );
          },
          onDistractionSelect: (canExpand, canShrink) {
            ctrl.onDistractionElementSelected(tab, canExpand, canShrink);
          },
          onDistractionClear: () {
            ctrl.onDistractionSelectionCleared(tab);
          },
          onDistractionHide: (selector, label, isModal) {
            ctrl.onDistractionElementHidden(tab, selector, label, isModal);
          },
        );
    ctrl.attachWebController(tab, wv);
    if (tab.id == ctrl.focusedTab.id) {
      unawaited(wv.setActive());
    }
  }

  @override
  Widget build(BuildContext context) {
    if (!kIsWeb && Platform.isMacOS) {
      return RepaintBoundary(
        child: AppKitView(
          viewType: AurexBridgeContracts.webViewType,
          creationParams: _creationParams,
          creationParamsCodec: const StandardMessageCodec(),
          gestureRecognizers: _gestureRecognizers,
          onPlatformViewCreated: _onPlatformViewCreated,
        ),
      );
    }
    return RepaintBoundary(
      child: PlatformViewLink(
        viewType: AurexBridgeContracts.webViewType,
        surfaceFactory: (context, controller) {
          final isPipHosted = widget.pipMode ||
              widget.ctrl.overlayHostedTabId == widget.tab.id;
          return AndroidViewSurface(
            controller: controller as AndroidViewController,
            gestureRecognizers: isPipHosted
                ? const <Factory<OneSequenceGestureRecognizer>>{}
                : _gestureRecognizers,
            hitTestBehavior: isPipHosted
                ? PlatformViewHitTestBehavior.transparent
                : PlatformViewHitTestBehavior.opaque,
          );
        },
        onCreatePlatformView: (params) {
          final dir = Directionality.maybeOf(context) ?? TextDirection.ltr;
          final perf = AurexPerfTier.instance;
          final AndroidViewController controller;
          if (perf.sdkInt >= 29) {
            controller = PlatformViewsService.initSurfaceAndroidView(
              id: params.id,
              viewType: AurexBridgeContracts.webViewType,
              layoutDirection: dir,
              creationParams: _creationParams,
              creationParamsCodec: const StandardMessageCodec(),
              onFocus: () => params.onFocusChanged(true),
            );
          } else {
            controller = PlatformViewsService.initExpensiveAndroidView(
              id: params.id,
              viewType: AurexBridgeContracts.webViewType,
              layoutDirection: dir,
              creationParams: _creationParams,
              creationParamsCodec: const StandardMessageCodec(),
              onFocus: () => params.onFocusChanged(true),
            );
          }
          controller
            ..addOnPlatformViewCreatedListener(params.onPlatformViewCreated)
            ..addOnPlatformViewCreatedListener(_onPlatformViewCreated)
            ..create();
          return controller;
        },
      ),
    );
  }
}

