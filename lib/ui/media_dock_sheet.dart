import 'dart:async';
import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/media_coordinator.dart';
import '../core/engines/media_tools_engine.dart';
import '../core/social_extractor.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/glass_fx.dart';
import '../theme/favicon_avatar.dart';
import '../theme/download_thumb_tile.dart';
import '../theme/file_type_tile.dart';
import 'audio_player_screen.dart';
import '../core/native_bridge.dart';
import 'image_gallery_sheet.dart';
import 'panels_sheet.dart';

class MediaDockSheet extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  const MediaDockSheet({super.key, required this.ctrl, required this.tab});

  @override
  State<MediaDockSheet> createState() => _MediaDockSheetState();
}

class _MediaDockSheetState extends State<MediaDockSheet> {
  static const _speeds = [0.75, 1.0, 1.25, 1.5, 2.0];
  double? _scrubSec;

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final tab = widget.tab;
    final p = AurexPalette.of(context);

    return AnimatedBuilder(
      animation: Listenable.merge([ctrl, ctrl.mediaRevision, ctrl.centralMedia.snapshot, ctrl.downloads, MediaCoordinator.instance]),
      builder: (context, _) {
        final dark = p.dark;
        final accent = tab.incognito ? const Color(0xFFBF5AF2) : ctrl.accentColor;
        final ms = tab.mediaState;
        final streams = tab.detectedStreams;
        final liveDls = ctrl.downloads.items.where((d) => d.status != DlStatus.done).take(4).toList();
        final doneCount = ctrl.downloads.items.where((d) => d.status == DlStatus.done).length;
        final host = hostOfUrl(tab.url);

        final topPad = AurexGlassScaffold.scrollTopPadding(context, hasSubtitle: true);
        final botPad = MediaQuery.paddingOf(context).bottom + 36;
        return AurexGlassScaffold(
          title: ctrl.t('Media'),
          subtitle: ms.hasActiveMedia
              ? (ms.playing ? ctrl.t('Playing') : ctrl.t('Paused'))
              : (streams.isNotEmpty ? '${streams.length} detected' : 'Playback & downloads'),
          onClose: () => Navigator.pop(context),
          dark: dark,
          pureOled: ctrl.pureOled,
          privateMode: tab.incognito,
          wallpaperId: ctrl.wallpaperId,
          trailing: [
            if (MediaCoordinator.instance.hasActiveOwner)
              GlassIconButton(
                icon: AppleIcons.close,
                semanticLabel: 'Stop all media',
                size: 44,
                iconSize: 18,
                filled: false,
                tint: p.badText,
                onTap: () {
                  AurexHaptics.tap();
                  ctrl.stopAllMedia();
                },
              ),
            if (!tab.isHome)
              GlassIconButton(
                icon: AppleIcons.image,
                semanticLabel: 'Page Images',
                size: 44,
                iconSize: 19,
                filled: false,
                tint: accent,
                onTap: () {
                  AurexHaptics.windowOpen();
                  Navigator.push(
                    context,
                    AurexPageRoute.push(PageImageGallerySheet(ctrl: ctrl, tab: tab)),
                  );
                },
              ),
            GlassIconButton(
              icon: AppleIcons.movie,
              semanticLabel: 'Media Hub',
              size: 44,
              iconSize: 19,
              filled: false,
              tint: accent,
              onTap: () {
                Navigator.pop(context);
                NativeBridge.openAurexPlayerWindow();
              },
            ),
          ],
          body: AurexScrollEdgeWrapper(
            child: ListView(
              cacheExtent: 640,
              physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
              padding: EdgeInsets.fromLTRB(16, topPad, 16, botPad),
              children: [
                        // 1. Exact Kotlin `NowPlayingCard` (`MediaDock.kt` lines 270-420)
                        _buildNowPlayingCard(context, ctrl, tab, ms, host, p, accent),

                        // 1b. Per-Site Auto-Quality Preset Bar (`SiteQualityPrefs` + `MediaToolsEngine`)
                        if (host.isNotEmpty && tab.url.startsWith('http')) ...[
                          const SizedBox(height: 12),
                          _buildSiteQualityBar(ctrl, tab, host, p, accent),
                        ],

                        // 2. Detected Streams on This Page (`DetectedRow`)
                        if (streams.isNotEmpty) ...[
                          const SizedBox(height: 18),
                          AurexSectionHeader(
                            title: 'On this page (${streams.length})',
                            compact: true,
                            accent: accent,
                            actionLabel: ctrl.t('Download'),
                            onAction: () {
                              AurexHaptics.windowOpen();
                              showAurexModalSheet<void>(
                                context: context,
                                builder: (_) => MediaQualitySheet(ctrl: ctrl, tab: tab),
                              );
                            },
                          ),
                          const SizedBox(height: 10),
                          for (var i = 0; i < streams.take(8).length; i++) ...[
                            if (i > 0) const SizedBox(height: 9),
                            _buildDetectedRow(context, ctrl, tab, streams[i], p, accent),
                          ],
                        ],

                        if (tab.subtitleUrls.isNotEmpty) ...[
                          const SizedBox(height: 14),
                          GlassSurface(
                            radius: kVerticalCardRadius,
                            variant: GlassVariant.grouped,
                            useBlur: false,
                            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 11),
                            child: Row(
                              children: [
                                AppleIcon(AppleIcons.closedCaption, size: 19, color: p.goodText),
                                const SizedBox(width: 10),
                                Expanded(
                                  child: Text(
                                    '${tab.subtitleUrls.length} subtitle track${tab.subtitleUrls.length == 1 ? "" : "s"} auto-attached in Media3 Player',
                                    style: TextStyle(color: p.goodText, fontSize: 12.5, fontWeight: FontWeight.w600),
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ],

                        // 3. Active Downloads Summary (`DownloadSummary` + `DockDownloadRow`)
                        if (liveDls.isNotEmpty || doneCount > 0) ...[
                          const SizedBox(height: 18),
                          AurexSectionHeader(
                            title: ctrl.t('Downloads'),
                            compact: true,
                            accent: accent,
                            actionLabel: doneCount > 0 ? '$doneCount done' : 'Show all',
                            onAction: () {
                              Navigator.pop(context);
                              Navigator.push(
                                context,
                                AurexPageRoute.push(LibraryPanelSheet(ctrl: ctrl, initialKind: PanelKind.downloads)),
                              );
                            },
                          ),
                          const SizedBox(height: 10),
                          if (liveDls.isEmpty)
                            GlassSurface(
                              radius: kVerticalCardRadius,
                              variant: GlassVariant.grouped,
                              useBlur: false,
                              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
                              onTap: () {
                                Navigator.pop(context);
                                Navigator.push(
                                  context,
                                  AurexPageRoute.push(LibraryPanelSheet(ctrl: ctrl, initialKind: PanelKind.downloads)),
                                );
                              },
                              child: Row(
                                children: [
                                  AppleIcon(AppleIcons.download, size: 19, color: accent),
                                  const SizedBox(width: 10),
                                  Expanded(
                                    child: Text(
                                      '$doneCount downloaded file${doneCount == 1 ? "" : "s"} ready',
                                      style: TextStyle(color: p.textPrimary, fontSize: 14, fontWeight: FontWeight.w500),
                                    ),
                                  ),
                                  AppleIcon(AppleIcons.chevronRight, size: 15, color: p.textTertiary),
                                ],
                              ),
                            )
                          else
                            for (var i = 0; i < liveDls.length; i++) ...[
                              if (i > 0) const SizedBox(height: 8),
                              _buildDockDownloadRow(ctrl, liveDls[i], p, accent),
                            ],
                        ],
              ],
            ),
          ),
        );
      },
    );
  }

  Widget _buildSiteQualityBar(
    BrowserController ctrl,
    BrowserTab tab,
    String host,
    AurexPalette p,
    Color accent,
  ) {
    final current = SiteQualityPrefs.getForSite(tab.url) ?? SiteQualityPrefs.defaultQuality;
    final hasOverride = SiteQualityPrefs.getForSite(tab.url) != null;
    const presets = [0, MediaToolsEngine.bestQuality, 2160, 1440, 1080, 720, 480, 360];
    final available = presets.where((h) => h <= 0 || h == MediaToolsEngine.bestQuality || MediaToolsEngine.supportsHeightOnDevice(h)).toList();

    return GlassSurface(
      radius: kVerticalCardRadius,
      variant: GlassVariant.grouped,
      useBlur: false,
      padding: const EdgeInsets.symmetric(vertical: 10),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 12),
            child: Row(
              children: [
                AppleIcon(AppleIcons.highQuality, size: 16, color: accent),
                const SizedBox(width: 7),
                Expanded(
                  child: Text(
                    hasOverride ? 'Quality for $host' : 'Preferred quality',
                    style: TextStyle(color: p.textPrimary, fontSize: 13, fontWeight: FontWeight.w600),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                ),
                if (hasOverride)
                  GlowPress(
                    onTap: () async {
                      AurexHaptics.tick();
                      await SiteQualityPrefs.setForSite(tab.url, null);
                      await ctrl.applyPageAutoQuality(tab, forceReset: true);
                      if (mounted) setState(() {});
                    },
                    radius: 10,
                    child: Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                      child: Text('Reset', style: TextStyle(color: accent, fontSize: 11.5, fontWeight: FontWeight.w700)),
                    ),
                  ),
              ],
            ),
          ),
          const SizedBox(height: 8),
          AurexHorizontalFade(
            child: SizedBox(
              height: 30,
              child: ListView.separated(
                cacheExtent: 640,
                scrollDirection: Axis.horizontal,
                padding: const EdgeInsets.symmetric(horizontal: 12),
              itemCount: available.length,
              separatorBuilder: (_, __) => const SizedBox(width: 6),
              itemBuilder: (_, idx) {
                final h = available[idx];
                final active = current == h;
                return GlowPress(
                  onTap: () async {
                    AurexHaptics.tick();
                    await SiteQualityPrefs.setForSite(tab.url, h == 0 ? null : h);
                    await ctrl.applyPageAutoQuality(tab, forceReset: true);
                    ctrl.notify('Quality · ${MediaToolsEngine.qualityPresetLabel(h)}');
                    if (mounted) setState(() {});
                  },
                  radius: 99,
                  child: Container(
                    padding: const EdgeInsets.symmetric(horizontal: 11),
                    alignment: Alignment.center,
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(99),
                      color: active ? accent : p.surfaceVariant,
                    ),
                    child: Text(
                      MediaToolsEngine.qualityPresetLabel(h),
                      style: TextStyle(
                        color: active ? Colors.white : p.textPrimary,
                        fontSize: 12,
                        fontWeight: FontWeight.w700,
                      ),
                    ),
                  ),
                );
              },
            ),
          ),
          ),
        ],
      ),
    );
  }

  Widget _buildNowPlayingCard(
    BuildContext context,
    BrowserController ctrl,
    BrowserTab tab,
    PageMediaState ms,
    String host,
    AurexPalette p,
    Color accent,
  ) {
    final hasMedia = ms.hasActiveMedia;
    final dur = ms.durationSec;
    final pos = _scrubSec ?? ms.currentTimeSec;
    final isLive = hasMedia && dur <= 0.5;
    final firstStream = tab.detectedStreams.isNotEmpty ? tab.detectedStreams.first : null;
    final mediaThumbUrl = ctrl.resolveMediaThumbUrl(tab);
    final fallbackBadge = SiteBadge(
      host: host.isEmpty ? 'Aurex' : host,
      size: 68,
      letter: tab.displayTitle,
    );

    return GlassSurface(
      radius: kCardRadius,
      variant: GlassVariant.grouped,
      useBlur: false,
      padding: const EdgeInsets.all(18),
      child: Column(
        children: [
          Row(
            children: [
              AnimatedScale(
                scale: ms.playing ? 1.0 : 0.92,
                duration: const Duration(milliseconds: 220),
                curve: AurexMotion.easeApple,
                child: mediaThumbUrl.isNotEmpty
                    ? ClipRRect(
                        borderRadius: BorderRadius.circular(14),
                        child: SizedBox(
                          width: 82,
                          height: 54,
                          child: Image.network(
                            mediaThumbUrl,
                            fit: BoxFit.cover,
                            cacheWidth: 256,
                            errorBuilder: (_, __, ___) => fallbackBadge,
                          ),
                        ),
                      )
                    : fallbackBadge,
              ),
              const SizedBox(width: 14),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      hasMedia ? 'NOW PLAYING' : 'PAGE MEDIA',
                      style: TextStyle(color: accent, fontSize: 11, fontWeight: FontWeight.w700, letterSpacing: 0.8),
                    ),
                    const SizedBox(height: 2),
                    Text(
                      ms.title.isNotEmpty ? ms.title : (hasMedia ? tab.displayTitle : 'No active media on this page'),
                      style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w600, letterSpacing: -0.3),
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                    ),
                    if (host.isNotEmpty)
                      Text(host, style: TextStyle(color: p.textSecondary, fontSize: 13), maxLines: 1, overflow: TextOverflow.ellipsis),
                  ],
                ),
              ),
              const SizedBox(width: 8),
              _EqBars(active: ms.playing, color: accent),
            ],
          ),

          if (hasMedia) ...[
            const SizedBox(height: 14),
            GlassSlider(
              value: dur > 0 ? pos.clamp(0.0, dur) : 0.0,
              min: 0.0,
              max: dur > 0 ? dur : 1.0,
              accent: accent,
              onChanged: (v) {
                if (dur <= 0) return;
                setState(() => _scrubSec = v);
              },
              onChangeEnd: (v) {
                setState(() => _scrubSec = null);
                if (dur > 0) {
                  ctrl.webControllers[tab.id]?.mediaControl('seekAbs', value: v);
                }
              },
            ),
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 8),
              child: Row(
                children: [
                  Text(
                    formatDurationSec(pos),
                    style: TextStyle(color: p.textTertiary, fontSize: 12, fontFeatures: const [FontFeature.tabularFigures()]),
                  ),
                  const Spacer(),
                  Text(
                    isLive ? ctrl.t('LIVE') : '-${formatDurationSec((dur - pos).clamp(0.0, dur))}',
                    style: TextStyle(
                      color: isLive ? p.badText : p.textTertiary,
                      fontSize: 12,
                      fontWeight: isLive ? FontWeight.w700 : FontWeight.w400,
                      fontFeatures: const [FontFeature.tabularFigures()],
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 10),
            Row(
              mainAxisAlignment: MainAxisAlignment.spaceEvenly,
              children: [
                GlassPillButton(
                  text: '-10s',
                  padding: const EdgeInsets.symmetric(horizontal: 15, vertical: 10),
                  onTap: () => ctrl.webControllers[tab.id]?.mediaControl('seekBy', value: -10),
                ),
                GlassIconButton(
                  icon: ms.playing ? AppleIcons.pause : AppleIcons.playArrow,
                  semanticLabel: ms.playing ? ctrl.t('Pause') : ctrl.t('Play'),
                  size: 64,
                  iconSize: 28,
                  accentFill: accent,
                  onTap: () => ctrl.webControllers[tab.id]?.mediaControl('toggle'),
                ),
                GlassPillButton(
                  text: '+10s',
                  padding: const EdgeInsets.symmetric(horizontal: 15, vertical: 10),
                  onTap: () => ctrl.webControllers[tab.id]?.mediaControl('seekBy', value: 10),
                ),
              ],
            ),
            const SizedBox(height: 14),
            Row(
              mainAxisAlignment: MainAxisAlignment.spaceBetween,
              children: _speeds.map((sp) {
                final active = (ms.rate - sp).abs() < 0.05;
                final lbl = sp == sp.roundToDouble() ? '${sp.round()}×' : '${sp}×';
                return GlowPress(
                  onTap: () {
                    AurexHaptics.tick();
                    ctrl.webControllers[tab.id]?.mediaControl('rate', value: sp);
                  },
                  radius: 99,
                  child: Container(
                    constraints: const BoxConstraints(minHeight: 36, minWidth: 48),
                    padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 7),
                    alignment: Alignment.center,
                    decoration: BoxDecoration(
                      borderRadius: BorderRadius.circular(99),
                      color: active ? accent : (p.dark ? Colors.white.withAlpha(16) : Colors.black.withAlpha(10)),
                    ),
                    child: Text(
                      lbl,
                      style: TextStyle(
                        color: active ? Colors.white : p.textPrimary,
                        fontSize: 12,
                        fontWeight: FontWeight.w700,
                        fontFeatures: const [FontFeature.tabularFigures()],
                      ),
                    ),
                  ),
                );
              }).toList(),
            ),
            const SizedBox(height: 12),
            Row(
              children: [
                Expanded(
                  child: GlassPillButton(
                    text: 'System PiP',
                    icon: AppleIcons.pictureInPictureAlt,
                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 11),
                    onTap: () {
                      Navigator.pop(context);
                      ctrl.triggerSystemPip();
                    },
                  ),
                ),
                if (firstStream != null || SocialMediaExtractor.isSupportedVideoPage(tab.url)) ...[
                  const SizedBox(width: 8),
                  Expanded(
                    child: GlassPillButton(
                      text: 'Aurex Player',
                      icon: AppleIcons.playCircle,
                      accent: true,
                      accentColor: accent,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 11),
                      onTap: () async {
                        Navigator.pop(context);
                        final ok = await ctrl.openPageInAurexPlayer(tab);
                        if (!ok && firstStream != null) {
                          unawaited(ctrl.openStreamInMedia3(tab, firstStream));
                        }
                      },
                    ),
                  ),
                  if (firstStream != null) ...[
                    const SizedBox(width: 8),
                    GlassIconButton(
                      icon: AppleIcons.musicNote,
                    semanticLabel: 'Audio only',
                    size: 44,
                    iconSize: 18,
                    tint: kMusicRed,
                    onTap: () async {
                      await ctrl.playAudioQueue([
                        AudioTrackItem(
                          uri: firstStream.url,
                          title: tab.displayTitle,
                          artist: host,
                          ua: firstStream.ua,
                          referer: firstStream.referer.isNotEmpty ? firstStream.referer : tab.url,
                          cookie: firstStream.cookie,
                        ),
                      ]);
                      if (context.mounted) {
                        Navigator.pop(context);
                        Navigator.push(context, AurexPageRoute.push(AudioPlayerScreen(ctrl: ctrl)));
                      }
                    },
                  ),
                  ],
                ],
              ],
            ),
          ] else ...[
            const SizedBox(height: 12),
            Text(
              'Start playing any video or audio on the page to control playback, speed, PiP, or download.',
              style: TextStyle(color: p.textSecondary, fontSize: 12.5, height: 1.4),
              textAlign: TextAlign.center,
            ),
            if (!tab.isHome) ...[
              const SizedBox(height: 12),
              Row(
                children: [
                  Expanded(
                    child: GlassPillButton(
                      text: 'Scan media',
                      icon: AppleIcons.download,
                      accent: true,
                      accentColor: accent,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 11),
                      onTap: () {
                        AurexHaptics.windowOpen();
                        showAurexModalSheet<void>(
                          context: context,
                          builder: (_) => MediaQualitySheet(ctrl: ctrl, tab: tab),
                        );
                      },
                    ),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: GlassPillButton(
                      text: 'Page images',
                      icon: AppleIcons.image,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 11),
                      onTap: () {
                        AurexHaptics.windowOpen();
                        Navigator.push(
                          context,
                          AurexPageRoute.push(PageImageGallerySheet(ctrl: ctrl, tab: tab)),
                        );
                      },
                    ),
                  ),
                ],
              ),
            ],
          ],
        ],
      ),
    );
  }

  Widget _buildDetectedRow(
    BuildContext context,
    BrowserController ctrl,
    BrowserTab tab,
    DetectedStream s,
    AurexPalette p,
    Color accent,
  ) {
    final isAud = s.kind == 'AUDIO';
    final kindLabel = isAud ? 'AUDIO' : (s.kind == 'HLS' ? 'HLS' : (s.kind == 'DASH' ? 'DASH' : 'VIDEO'));
    final nameGuess = tab.displayTitle.isNotEmpty ? tab.displayTitle : hostOfUrl(s.url);

    return GlassSurface(
      radius: kVerticalCardRadius,
      variant: GlassVariant.grouped,
      useBlur: false,
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
      onTap: () async {
        if (isAud) {
          await ctrl.playAudioQueue([
            AudioTrackItem(
              uri: s.url,
              title: nameGuess,
              artist: hostOfUrl(tab.url),
              ua: s.ua,
              referer: s.referer.isNotEmpty ? s.referer : tab.url,
              cookie: s.cookie,
            ),
          ]);
          if (context.mounted) {
            Navigator.pop(context);
            Navigator.push(context, AurexPageRoute.push(AudioPlayerScreen(ctrl: ctrl)));
          }
        } else {
          Navigator.pop(context);
          ctrl.openStreamInMedia3(tab, s);
        }
      },
      child: Row(
        children: [
          FileTypeTile(name: nameGuess, kindLabel: kindLabel, size: 42),
          const SizedBox(width: 11),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  '${s.kind}${s.sizeBytes > 0 ? " · ${formatBytes(s.sizeBytes)}" : " stream"}',
                  style: TextStyle(
                    color: p.textPrimary,
                    fontSize: 14,
                    fontWeight: FontWeight.w600,
                    fontFeatures: const [FontFeature.tabularFigures()],
                  ),
                  maxLines: 1,
                ),
                Text(
                  hostOfUrl(s.url),
                  style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                ),
              ],
            ),
          ),
          if (!isAud)
            GlassIconButton(
              icon: AppleIcons.pictureInPictureAlt,
              semanticLabel: 'Floating Mini-PiP',
              size: 44,
              iconSize: 17,
              filled: false,
              tint: accent,
              onTap: () {
                Navigator.pop(context);
                ctrl.openInlineMiniPip(
                  url: s.url,
                  title: tab.displayTitle,
                  ua: s.ua,
                  referer: s.referer.isNotEmpty ? s.referer : tab.url,
                  cookie: s.cookie,
                  subtitleUrl: tab.subtitleUrls.isNotEmpty ? tab.subtitleUrls.first : '',
                );
              },
            ),
          GlassIconButton(
            icon: AppleIcons.download,
            semanticLabel: ctrl.t('Download'),
            size: 44,
            iconSize: 17,
            filled: false,
            onTap: () {
              AurexHaptics.windowOpen();
              showAurexModalSheet<void>(
                context: context,
                builder: (_) => MediaQualitySheet(ctrl: ctrl, tab: tab),
              );
            },
          ),
        ],
      ),
    );
  }

  Widget _buildDockDownloadRow(BrowserController ctrl, DownloadItem d, AurexPalette p, Color accent) {
    final running = d.status == DlStatus.running;
    final merging = d.status == DlStatus.merging;
    final failed = d.status == DlStatus.failed;
    final etaStr = running && d.speedBytesPerSec > 0 && d.etaSeconds > 0 ? ' · ${formatEta(d.etaSeconds)}' : '';
    final sub = switch (d.status) {
      DlStatus.scheduled => formatScheduleLabel(d.scheduledAtMs),
      DlStatus.merging => 'Remuxing…',
      DlStatus.failed => d.error ?? 'Failed',
      _ => '${d.progressPercent}%${d.hasParts && d.totalPartCount > 1 ? " · ${d.donePartCount}/${d.totalPartCount}p" : ""}${d.speedBytesPerSec > 0 ? " · ${formatBytes(d.speedBytesPerSec)}/s" : ""}$etaStr',
    };
    final barCol = failed ? p.bad : accent;
    final barVal = merging ? null : ((d.totalBytes > 0 || d.hlsTotalSegments > 0) ? d.progress.clamp(0.02, 1.0) : null);

    return GlassSurface(
      radius: kVerticalCardRadius,
      variant: GlassVariant.grouped,
      useBlur: false,
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
      child: Column(
        children: [
          Row(
            children: [
              DownloadThumbTile(
                item: d,
                width: 54,
                height: 36,
                radius: 9,
                accentColor: accent,
              ),
              const SizedBox(width: 10),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      d.fileName,
                      style: TextStyle(color: p.textPrimary, fontSize: 13.5, fontWeight: FontWeight.w600),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                    const SizedBox(height: 1.5),
                    Text(
                      sub,
                      style: TextStyle(
                        color: failed ? p.badText : accent,
                        fontSize: 11.5,
                        fontWeight: FontWeight.w600,
                        fontFeatures: const [FontFeature.tabularFigures()],
                      ),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ],
                ),
              ),
              GlassIconButton(
                icon: running ? AppleIcons.pause : (failed ? AppleIcons.refresh : AppleIcons.playArrow),
                semanticLabel: running ? ctrl.t('Pause') : ctrl.t('Resume'),
                size: 44,
                iconSize: 17,
                tint: barCol,
                onTap: merging ? () {} : () => running ? ctrl.downloads.pause(d) : ctrl.downloads.resume(d),
              ),
            ],
          ),
          const SizedBox(height: 7),
          ClipRRect(
            borderRadius: BorderRadius.circular(99),
            child: LinearProgressIndicator(
              value: barVal,
              minHeight: 4.5,
              color: barCol,
              backgroundColor: p.track,
            ),
          ),
        ],
      ),
    );
  }
}

class _EqBars extends StatefulWidget {
  final bool active;
  final Color color;
  const _EqBars({required this.active, required this.color});

  @override
  State<_EqBars> createState() => _EqBarsState();
}

class _EqBarsState extends State<_EqBars> with SingleTickerProviderStateMixin {
  late final AnimationController _ac;

  @override
  void initState() {
    super.initState();
    _ac = AnimationController(vsync: this, duration: const Duration(milliseconds: 620));
    if (widget.active) _ac.repeat(reverse: true);
  }

  @override
  void didUpdateWidget(covariant _EqBars oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.active && !_ac.isAnimating) {
      _ac.repeat(reverse: true);
    } else if (!widget.active && _ac.isAnimating) {
      _ac.stop();
    }
  }

  @override
  void dispose() {
    _ac.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: _ac,
      builder: (_, __) {
        final v = widget.active ? _ac.value : 0.25;
        final heights = [
          6.0 + 14.0 * v,
          6.0 + 14.0 * (1.0 - (v - 0.5).abs() * 2.0),
          6.0 + 14.0 * (1.0 - v),
        ];
        return Row(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.end,
          children: heights
              .map((h) => Container(
                    width: 3.5,
                    height: h,
                    margin: const EdgeInsets.symmetric(horizontal: 1.5),
                    decoration: BoxDecoration(
                      color: widget.color,
                      borderRadius: BorderRadius.circular(99),
                    ),
                  ))
              .toList(),
        );
      },
    );
  }
}
