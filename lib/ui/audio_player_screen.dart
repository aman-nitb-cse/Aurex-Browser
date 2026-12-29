import 'dart:async';
import 'dart:io';
import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/media_coordinator.dart';
import '../core/engines/perf_tools.dart';
import '../core/engines/player_prefs_engine.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import 'player_hud_widgets.dart';

import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
class AudioPlayerScreen extends StatefulWidget {
  final BrowserController ctrl;
  const AudioPlayerScreen({super.key, required this.ctrl});

  @override
  State<AudioPlayerScreen> createState() => _AudioPlayerScreenState();
}

class _AudioPlayerScreenState extends State<AudioPlayerScreen> {
  double? _dragPosMs;
  bool _showRemaining = true;
  String _artUri = '';
  String? _artPath;
  Timer? _webTickTimer;
  int _webSleepEndMs = 0;
  bool _webSleepEndOfTrack = false;
  String _webSleepTrackKey = '';

  static const _eqNames = ['Flat', 'Bass', 'Vocal', 'Cinema'];
  static const _speeds = [0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5];

  BrowserTab? get _webTab => widget.ctrl.webAudioPlayerTab;
  bool get _isWebConnected => _webTab != null;

  void _syncWebTickTimer(bool active) {
    if (active) {
      if (_webTickTimer != null) return;
      _webTickTimer = Timer.periodic(const Duration(milliseconds: 1000), (_) {
        if (!mounted) return;
        final tab = _webTab;
        if (tab == null) {
          _syncWebTickTimer(false);
          return;
        }
        final st = tab.mediaState;
        if (_webSleepEndOfTrack && _webSleepTrackKey.isNotEmpty) {
          final curKey = '${tab.url}|${st.title}';
          if (curKey != _webSleepTrackKey || (st.durationSec > 5 && st.currentTimeSec >= st.durationSec - 1.0)) {
            _webSleepEndOfTrack = false;
            _webSleepTrackKey = '';
            unawaited(widget.ctrl.webControllers[tab.id]?.mediaControl('pause'));
          }
        }
        if (_webSleepEndMs > 0 && DateTime.now().millisecondsSinceEpoch >= _webSleepEndMs) {
          _webSleepEndMs = 0;
          unawaited(widget.ctrl.webControllers[tab.id]?.mediaControl('pause'));
        }
        if (st.playing && _dragPosMs == null) {
          setState(() {});
        }
      });
    } else {
      _webTickTimer?.cancel();
      _webTickTimer = null;
    }
  }

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) widget.ctrl.setAudioPlayerScreenOpen(true);
    });
    _syncWebTickTimer(_webTab != null);
  }

  @override
  void dispose() {
    _webTickTimer?.cancel();
    final st = widget.ctrl.audioStateNotifier.value;
    if (st.active && st.uri.isNotEmpty && st.durationMs >= 10000) {
      if (st.uri.startsWith('http://') || st.uri.startsWith('https://')) {
        final meta = widget.ctrl.nativeAudioMetaFor(st.uri);
        if (meta != null && meta.pageUrl.isNotEmpty) {
          widget.ctrl.recordOnlineAudioProgress(
            pageUrl: meta.pageUrl,
            title: st.title,
            posSec: st.positionMs / 1000.0,
            durSec: st.durationMs / 1000.0,
            thumbnailUrl: meta.thumbnailUrl,
            force: true,
          );
        }
      } else {
        widget.ctrl.recordLocalAudioResume(st.uri, st.positionMs, st.durationMs, force: true);
      }
    }
    final tab = widget.ctrl.webAudioPlayerTab;
    if (tab != null && !tab.incognito && tab.url.startsWith('http') && tab.mediaState.durationSec >= 15.0 && tab.mediaState.currentTimeSec >= 5.0) {
      widget.ctrl.recordOnlineAudioProgress(
        pageUrl: tab.url,
        title: tab.mediaState.title.isNotEmpty ? tab.mediaState.title : tab.displayTitle,
        posSec: tab.mediaState.currentTimeSec,
        durSec: tab.mediaState.durationSec,
        thumbnailUrl: widget.ctrl.resolveMediaThumbUrl(tab),
        force: true,
      );
    }
    widget.ctrl.setAudioPlayerScreenOpen(false);
    super.dispose();
  }

  void _ensureAlbumArt(String uri) {
    if (uri.isEmpty || uri == _artUri) return;
    _artUri = uri;
    if (uri.startsWith('http://') || uri.startsWith('https://')) {
      _artPath = null;
      return;
    }
    final cached = NativeBridge.getCachedMediaThumbSync(uri, isVideo: false);
    if (cached != null) {
      _artPath = cached.isNotEmpty ? cached : null;
      return;
    }
    _artPath = null;
    NativeBridge.getMediaThumb(uri, isVideo: false).then((path) {
      if (!mounted || _artUri != uri) return;
      if (path != null && path.isNotEmpty && path != _artPath) {
        setState(() => _artPath = path);
      }
    });
  }

  void _webMediaControl(String cmd, {double? value}) {
    final tab = _webTab;
    if (tab == null) return;
    final wv = widget.ctrl.webControllers[tab.id];
    if (wv == null) return;
    if (cmd == 'play' || cmd == 'pause') {
      final wantPlay = cmd == 'play';
      tab.mediaState = tab.mediaState.copyWith(
        playing: wantPlay,
        userInitiated: wantPlay ? true : tab.mediaState.userInitiated,
      );
      widget.ctrl.mediaRevision.value++;
    } else if (cmd == 'seekTo' && value != null) {
      tab.mediaState = tab.mediaState.copyWith(currentTimeSec: value);
      widget.ctrl.mediaRevision.value++;
    } else if (cmd == 'setRate' && value != null) {
      tab.mediaState = tab.mediaState.copyWith(rate: value);
      widget.ctrl.mediaRevision.value++;
    }
    unawaited(value != null ? wv.mediaControl(cmd, value: value) : wv.mediaControl(cmd));
    if (mounted) setState(() {});
  }

  static String _formatTagOf(AudioTrackItem? track) {
    if (track == null) return '';
    final clean = track.uri.split('?').first;
    final dot = clean.lastIndexOf('.');
    if (dot >= 0 && dot + 1 < clean.length) {
      final ext = clean.substring(dot + 1).toUpperCase();
      if (ext.length >= 2 && ext.length <= 5 && RegExp(r'^[A-Z0-9]+$').hasMatch(ext)) {
        return ext;
      }
    }
    return 'AUDIO';
  }

  static String _fmtSpeed(double s) {
    final q = (s * 100).round();
    if (q % 100 == 0) return '${q ~/ 100}×';
    if (q % 10 == 0) return '${q ~/ 100}.${(q ~/ 10) % 10}×';
    return '${q ~/ 100}.${(q % 100).toString().padLeft(2, '0')}×';
  }

  void _shareCurrentTrack(AudioTrackItem? track) {
    if (track == null) return;
    AurexHaptics.tick();
    final uri = track.uri;
    if (uri.startsWith('http://') || uri.startsWith('https://')) {
      NativeBridge.shareText('${track.title}\n$uri');
    } else {
      NativeBridge.shareFile(uri, mime: 'audio/*');
    }
  }

  void _showMoreSheet(BuildContext context, AudioPlayerState st, AudioTrackItem? track) {
    AurexHaptics.windowOpen();
    showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.fromLTRB(12, 10, 12, 12),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const SheetHandle(),
                SettingsGroup(
                  nested: true,
                  children: [
                    if (track != null || _isWebConnected)
                      SettingsRow(
                        icon: AppleIcons.share,
                        iconColor: const Color(0xFF0A84FF),
                        title: widget.ctrl.t('Share'),
                        onTap: () {
                          Navigator.pop(ctx);
                          final wt = _webTab;
                          if (wt != null) {
                            AurexHaptics.tick();
                            final t = wt.mediaState.title.isNotEmpty ? wt.mediaState.title : wt.displayTitle;
                            NativeBridge.shareText('$t\n${wt.url}');
                          } else {
                            _shareCurrentTrack(track);
                          }
                        },
                      ),
                    if (!_isWebConnected)
                      SettingsRow(
                        icon: AppleIcons.equalizer,
                        iconColor: const Color(0xFF7D5CFF),
                        title: 'Equalizer',
                        value: _eqNames[st.eqPreset.clamp(0, 3)],
                        chevron: true,
                        onTap: () {
                          Navigator.pop(ctx);
                          _showEqSheet(context, st);
                        },
                      ),
                    SettingsRow(
                      icon: AppleIcons.close,
                      iconColor: const Color(0xFFFF453A),
                      title: 'Stop playback',
                      destructive: true,
                      onTap: () async {
                        Navigator.pop(ctx);
                        final wt = _webTab;
                        if (wt != null) {
                          _webMediaControl('pause');
                          if (widget.ctrl.webAudioPillTabId == wt.id) {
                            widget.ctrl.closeWebAudioPill(pauseMedia: true);
                          }
                          widget.ctrl.closeConnectedWebAudioPlayer();
                        } else {
                          await NativeBridge.audioStop();
                          MediaCoordinator.instance.releaseIfOwner(MediaOwner.audioEngine);
                        }
                        if (context.mounted) Navigator.pop(context);
                      },
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  void _showQueueSheet(BuildContext context, AurexPalette p) {
    AurexHaptics.windowOpen();
    showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => ValueListenableBuilder<AudioPlayerState>(
        valueListenable: widget.ctrl.audioStateNotifier,
        builder: (_, cur, __) {
          return DraggableScrollableSheet(
            initialChildSize: 0.62,
            minChildSize: 0.4,
            maxChildSize: 0.88,
            expand: false,
            builder: (_, sc) => Padding(
              padding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
              child: GlassSurface(
                radius: kSheetRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    const SheetHandle(),
                    AurexSectionHeader(
                      title: 'Up Next (${cur.queue.length})',
                      compact: true,
                      accent: widget.ctrl.accentColor,
                    ),
                    const SizedBox(height: 10),
                    Expanded(
                      child: GlassSurface(
                        radius: kNestedRadius,
                        variant: GlassVariant.nested,
                        useBlur: false,
                        child: ListView.separated(
                          cacheExtent: 640,
                          controller: sc,
                          physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                          itemCount: cur.queue.length,
                          separatorBuilder: (_, __) => const GlassDivider(indent: 48),
                          itemBuilder: (_, idx) {
                            final tr = cur.queue[idx];
                            final isCurrent = idx == cur.index;
                            final accent = widget.ctrl.accentColor;
                            return GlowPress(
                              radius: 14,
                              haptic: false,
                              onTap: () {
                                AurexHaptics.tick();
                                NativeBridge.audioJumpTo(idx);
                                Navigator.pop(ctx);
                              },
                              child: Padding(
                                padding: const EdgeInsets.symmetric(vertical: 8, horizontal: 10),
                                child: Row(
                                  children: [
                                    SettingsSquircle(
                                      icon: isCurrent ? AppleIcons.audiotrack : AppleIcons.musicNote,
                                      color: isCurrent ? accent : const Color(0xFF464E70),
                                      size: 30,
                                    ),
                                    const SizedBox(width: 10),
                                    Expanded(
                                      child: Column(
                                        crossAxisAlignment: CrossAxisAlignment.start,
                                        children: [
                                          Text(
                                            tr.title,
                                            style: TextStyle(
                                              color: isCurrent ? accent : p.textPrimary,
                                              fontSize: 13.5,
                                              fontWeight: isCurrent ? FontWeight.w700 : FontWeight.w500,
                                            ),
                                            maxLines: 1,
                                            overflow: TextOverflow.ellipsis,
                                          ),
                                          if (tr.artist.isNotEmpty)
                                            Text(
                                              tr.artist,
                                              style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                            ),
                                        ],
                                      ),
                                    ),
                                    GlassIconButton(
                                      icon: AppleIcons.close,
                                      semanticLabel: 'Remove from queue',
                                      size: 30,
                                      iconSize: 14,
                                      filled: false,
                                      tint: p.textTertiary,
                                      onTap: () => NativeBridge.audioRemoveAt(idx),
                                    ),
                                  ],
                                ),
                              ),
                            );
                          },
                        ),
                      ),
                    ),
                  ],
                ),
              ),
            ),
          );
        },
      ),
    );
  }

  void _showSpeedSheet(BuildContext context, AurexPalette p) {
    AurexHaptics.windowOpen();
    showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => AnimatedBuilder(
        animation: Listenable.merge([widget.ctrl.audioStateNotifier, widget.ctrl.mediaRevision]),
        builder: (_, __) {
          final st = widget.ctrl.audioStateNotifier.value;
          final wt = _webTab;
          final speed = wt != null ? (wt.mediaState.rate > 0 ? wt.mediaState.rate : 1.0) : st.speed;
          return SafeArea(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
              child: GlassSurface(
                radius: kSheetRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.fromLTRB(16, 10, 16, 16),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    const SheetHandle(),
                    Row(
                      children: [
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text('Playback speed', style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w700)),
                              Text('Step ±0.25× · ${_fmtSpeed(speed)}', style: TextStyle(color: p.textSecondary, fontSize: 12)),
                            ],
                          ),
                        ),
                        GlassIconButton(
                          icon: AppleIcons.close,
                          semanticLabel: 'Close',
                          size: 32,
                          iconSize: 15,
                          filled: false,
                          onTap: () => Navigator.pop(ctx),
                        ),
                      ],
                    ),
                    const SizedBox(height: 12),
                    GlassSurface(
                      radius: 14,
                      variant: GlassVariant.nested,
                      useBlur: false,
                      padding: const EdgeInsets.all(6),
                      child: Row(
                        children: [
                          GlowPress(
                            onTap: () {
                              final next = (((speed - 0.25) / 0.25).round() * 0.25).clamp(0.25, 3.0);
                              AurexHaptics.tick();
                              if (_isWebConnected) {
                                _webMediaControl('setRate', value: next);
                              } else {
                                NativeBridge.audioSetSpeed(next);
                              }
                              PlayerPrefsEngine.instance.saveSpeedIfEnabled(next);
                            },
                            radius: 10,
                            child: GlassSurface(
                              radius: 10,
                              variant: GlassVariant.tile,
                              useBlur: false,
                              child: SizedBox(
                                width: 42,
                                height: 38,
                                child: Center(child: AppleIcon(AppleIcons.remove, size: 18, color: p.textPrimary)),
                              ),
                            ),
                          ),
                          Expanded(
                            child: GlowPress(
                              onTap: () {
                                AurexHaptics.tap();
                                if (_isWebConnected) {
                                  _webMediaControl('setRate', value: 1.0);
                                } else {
                                  NativeBridge.audioSetSpeed(1.0);
                                }
                                PlayerPrefsEngine.instance.saveSpeedIfEnabled(1.0);
                              },
                              radius: 10,
                              child: SizedBox(
                                height: 38,
                                child: Center(
                                  child: Text(
                                    _fmtSpeed(speed),
                                    style: TextStyle(
                                      color: (speed - 1.0).abs() > 0.02 ? widget.ctrl.accentColor : p.textPrimary,
                                      fontSize: 16.5,
                                      fontWeight: FontWeight.w700,
                                      fontFeatures: const [FontFeature.tabularFigures()],
                                    ),
                                  ),
                                ),
                              ),
                            ),
                          ),
                          GlowPress(
                            onTap: () {
                              final next = (((speed + 0.25) / 0.25).round() * 0.25).clamp(0.25, 3.0);
                              AurexHaptics.tick();
                              if (_isWebConnected) {
                                _webMediaControl('setRate', value: next);
                              } else {
                                NativeBridge.audioSetSpeed(next);
                              }
                              PlayerPrefsEngine.instance.saveSpeedIfEnabled(next);
                            },
                            radius: 10,
                            child: GlassSurface(
                              radius: 10,
                              variant: GlassVariant.tile,
                              useBlur: false,
                              child: SizedBox(
                                width: 42,
                                height: 38,
                                child: Center(child: AppleIcon(AppleIcons.add, size: 18, color: p.textPrimary)),
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                    const SizedBox(height: 10),
                    Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        for (int r = 0; r < _speeds.length; r += 4) ...[
                          if (r > 0) const SizedBox(height: 8),
                          Row(
                            children: [
                              for (int c = 0; c < 4; c++) ...[
                                if (c > 0) const SizedBox(width: 8),
                                Expanded(
                                  child: r + c >= _speeds.length
                                      ? const SizedBox.shrink()
                                      : Builder(
                                          builder: (_) {
                                            final sp = _speeds[r + c];
                                            final active = (speed - sp).abs() < 0.04;
                                            return GlowPress(
                                              onTap: () {
                                                AurexHaptics.tick();
                                                if (_isWebConnected) {
                                                  _webMediaControl('setRate', value: sp);
                                                } else {
                                                  NativeBridge.audioSetSpeed(sp);
                                                }
                                                PlayerPrefsEngine.instance.saveSpeedIfEnabled(sp);
                                                Navigator.pop(ctx);
                                              },
                                              radius: 99,
                                              child: Container(
                                                height: 36,
                                                decoration: BoxDecoration(
                                                  color: active ? widget.ctrl.accentColor : Colors.white.withAlpha(24),
                                                  borderRadius: BorderRadius.circular(99),
                                                ),
                                                alignment: Alignment.center,
                                                child: Text(
                                                  _fmtSpeed(sp),
                                                  style: TextStyle(
                                                    color: Colors.white,
                                                    fontSize: 12.5,
                                                    fontWeight: active ? FontWeight.w700 : FontWeight.w500,
                                                    fontFeatures: const [FontFeature.tabularFigures()],
                                                  ),
                                                ),
                                              ),
                                            );
                                          },
                                        ),
                                ),
                              ],
                            ],
                          ),
                        ],
                      ],
                    ),
                  ],
                ),
              ),
            ),
          );
        },
      ),
    );
  }

  void _showSleepSheet(BuildContext context) async {
    final opts = [
      (value: 0, label: 'Off', subtitle: null),
      (value: 5, label: '5 minutes', subtitle: null),
      (value: 10, label: '10 minutes', subtitle: null),
      (value: 15, label: '15 minutes', subtitle: null),
      (value: 30, label: '30 minutes', subtitle: null),
      (value: 45, label: '45 minutes', subtitle: null),
      (value: 60, label: '60 minutes', subtitle: null),
      (value: -1, label: 'End of current track', subtitle: null),
    ];
    final picked = await showGlassPickerSheet<int>(
      context,
      title: 'Sleep timer',
      selected: 0,
      accent: widget.ctrl.accentColor,
      options: opts,
    );
    if (picked == null) return;
    final wt = _webTab;
    if (wt != null) {
      if (picked == -1) {
        setState(() {
          _webSleepEndMs = 0;
          _webSleepEndOfTrack = true;
          _webSleepTrackKey = '${wt.url}|${wt.mediaState.title}';
        });
        widget.ctrl.notify('Sleep timer: end of track');
      } else if (picked > 0) {
        setState(() {
          _webSleepEndOfTrack = false;
          _webSleepTrackKey = '';
          _webSleepEndMs = DateTime.now().millisecondsSinceEpoch + picked * 60000;
        });
        widget.ctrl.notify('Sleep timer: $picked min');
      } else {
        setState(() {
          _webSleepEndOfTrack = false;
          _webSleepTrackKey = '';
          _webSleepEndMs = 0;
        });
        widget.ctrl.notify('Sleep timer off');
      }
      return;
    }
    if (picked == -1) {
      await NativeBridge.audioSetSleepTimer(minutes: 0, endOfTrack: true);
      widget.ctrl.notify('Sleep timer: end of track');
    } else {
      await NativeBridge.audioSetSleepTimer(minutes: picked, endOfTrack: false);
      widget.ctrl.notify(picked > 0 ? 'Sleep timer: $picked min' : 'Sleep timer off');
    }
  }

  void _showEqSheet(BuildContext context, AudioPlayerState st) async {
    final picked = await showGlassPickerSheet<int>(
      context,
      title: 'Equalizer',
      selected: st.eqPreset.clamp(0, 3),
      accent: widget.ctrl.accentColor,
      options: const [
        (value: 0, label: 'Flat', subtitle: null),
        (value: 1, label: 'Bass Boost', subtitle: null),
        (value: 2, label: 'Vocal', subtitle: null),
        (value: 3, label: 'Cinema', subtitle: null),
      ],
    );
    if (picked != null) {
      await NativeBridge.audioSetEqPreset(picked);
    }
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final accent = ctrl.accentColor;
    final darkTheme = ThemeData(
      useMaterial3: true,
      brightness: Brightness.dark,
      colorSchemeSeed: accent,
      scaffoldBackgroundColor: const Color(0xFF070911),
    );

    return Theme(
      data: darkTheme,
      child: Builder(
        builder: (context) {
          final p = AurexPalette.of(context);
          final skipSec = PlayerPrefsEngine.instance.config.doubleTapSeekSec;
          final skipMs = skipSec * 1000;

          return AnimatedBuilder(
            animation: Listenable.merge([ctrl, ctrl.audioStateNotifier, ctrl.mediaRevision]),
            builder: (context, _) {
              final webTab = ctrl.webAudioPlayerTab;
              final isWeb = webTab != null;
              _syncWebTickTimer(isWeb);
              final st = ctrl.audioStateNotifier.value;
              final track = !isWeb && (st.index >= 0 && st.index < st.queue.length) ? st.queue[st.index] : null;
              if (track != null) _ensureAlbumArt(track.uri);
              final webMs = webTab?.mediaState;
              final isActive = isWeb ? true : st.active;
              final isPlaying = isWeb ? (webMs?.playing ?? false) : st.playing;
              final isBuffering = !isWeb && st.buffering;
              final hasError = !isWeb && st.hasError;
              final errorPageUrl = !isWeb ? (ctrl.nativeAudioMetaFor(st.uri)?.pageUrl ?? '') : '';
              final displayTitle = isWeb
                  ? (webMs!.title.isNotEmpty ? webMs.title : webTab.displayTitle)
                  : (st.title.isNotEmpty ? st.title : 'Audio Track');
              final displayArtist = isWeb
                  ? (webMs!.artist.isNotEmpty ? webMs.artist : hostOfUrl(webTab.url).replaceFirst('www.', ''))
                  : (st.artist.isNotEmpty ? st.artist : 'Aurex Player');
              final favKey = isWeb ? webTab.url : (track?.uri ?? '');
              final isFav = favKey.isNotEmpty && ctrl.favoriteMediaUris.contains(favKey);
              final formatTag = isWeb
                  ? hostOfUrl(webTab.url).replaceFirst('www.', '').toUpperCase()
                  : _formatTagOf(track);
              final rawDurMs = isWeb ? ((webMs?.durationSec ?? 0.0) * 1000).round() : st.durationMs;
              final rawPosMs = isWeb ? ((webMs?.currentTimeSec ?? 0.0) * 1000).round() : st.positionMs;
              final durMs = rawDurMs > 0 ? rawDurMs.toDouble() : 1.0;
              final posMs = (_dragPosMs ?? rawPosMs.toDouble()).clamp(0.0, durMs);
              final remMs = (rawDurMs - posMs.round()).clamp(0, rawDurMs);
              final curSpeed = isWeb ? ((webMs?.rate ?? 1.0) > 0 ? webMs!.rate : 1.0) : st.speed;
              final speedLabel = formatPlayerSpeed(curSpeed);
              final netArtUrl = isWeb
                  ? (webMs!.artworkUrl.isNotEmpty ? webMs.artworkUrl : ctrl.resolveMediaThumbUrl(webTab))
                  : (track != null ? (ctrl.nativeAudioMetaFor(track.uri)?.thumbnailUrl ?? '') : '');
              final hasNetArt = netArtUrl.isNotEmpty;
              final hasLocalArt = !isWeb && _artPath != null && _artPath!.isNotEmpty;
              final hasArt = hasNetArt || hasLocalArt;
              final webSleepRemSec = _webSleepEndMs > 0
                  ? ((_webSleepEndMs - DateTime.now().millisecondsSinceEpoch) / 1000).ceil().clamp(0, 99999)
                  : 0;
              final sleepActive = isWeb
                  ? (_webSleepEndOfTrack || webSleepRemSec > 0)
                  : (st.sleepEndOfTrack || st.sleepRemainingSec > 0);
              final sleepLabel = isWeb
                  ? (_webSleepEndOfTrack
                      ? 'End'
                      : (webSleepRemSec > 0 ? '${((webSleepRemSec + 59) ~/ 60)}m' : ctrl.t('Sleep')))
                  : (st.sleepEndOfTrack
                      ? 'End'
                      : (st.sleepRemainingSec > 0 ? '${((st.sleepRemainingSec + 59) ~/ 60)}m' : ctrl.t('Sleep')));

              return DaybreakBackdrop(
                dark: true,
                pureOled: ctrl.pureOled,
                musicGlow: true,
                wallpaperId: ctrl.wallpaperId,
                child: lgw.GlassBackdropGroup(
                  child: AurexPlayerGlassLayer(
                    accent: accent,
                    child: Scaffold(
                  backgroundColor: Colors.transparent,
                  resizeToAvoidBottomInset: false,
                  body: SafeArea(
                    bottom: false,
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(18, 8, 18, 14),
                      child: Column(
                        children: [
                          // 1. Unified Liquid Glass Top Bar (matching Video Player HUD orbs)
                          Row(
                            children: [
                              AurexLiquidPlayerOrb(
                                size: 42,
                                tooltip: 'Close audio player',
                                onTap: () {
                                  AurexHaptics.tap();
                                  Navigator.pop(context);
                                },
                                child: const AppleIcon(
                                  AppleIcons.chevronDown,
                                  size: 20,
                                  color: Colors.white,
                                ),
                              ),
                              Expanded(
                                child: Column(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    Text(
                                      'NOW PLAYING',
                                      style: TextStyle(
                                        color: Colors.white.withAlpha(166),
                                        fontSize: 10.5,
                                        fontWeight: FontWeight.w700,
                                        letterSpacing: 1.1,
                                      ),
                                      maxLines: 1,
                                    ),
                                    if (formatTag.isNotEmpty) ...[
                                      const SizedBox(height: 2),
                                      Text(
                                        formatTag,
                                        style: TextStyle(
                                          color: Colors.white.withAlpha(218),
                                          fontSize: 11.5,
                                          fontWeight: FontWeight.w600,
                                        ),
                                        maxLines: 1,
                                      ),
                                    ],
                                  ],
                                ),
                              ),
                              AurexLiquidPlayerOrb(
                                size: 42,
                                tooltip: 'Audio options',
                                onTap: () => _showMoreSheet(context, st, track),
                                child: const AppleIcon(
                                  AppleIcons.moreVert,
                                  size: 18,
                                  color: Colors.white,
                                ),
                              ),
                            ],
                          ),

                          Expanded(
                            child: !isActive
                                ? AurexEmptyState(
                                    icon: AppleIcons.musicNote,
                                    title: 'No audio playing',
                                    subtitle: 'Pick a song or play any video as audio from Aurex Player.',
                                  )
                                : Column(
                                    crossAxisAlignment: CrossAxisAlignment.stretch,
                                    children: [
                                      const Spacer(),

                                      // 2. Hero Album Artwork Card (Real art + Apple Music spring scale + waveform pill)
                                      Center(
                                        child: AnimatedScale(
                                          scale: isPlaying ? 1.0 : 0.90,
                                          duration: AurexMotion.fluid,
                                          curve: AurexMotion.easeApple,
                                          child: LayoutBuilder(
                                            builder: (ctx, _) {
                                              final side = (MediaQuery.sizeOf(ctx).width * 0.76).clamp(200.0, 296.0);
                                              return Container(
                                                width: side,
                                                height: side,
                                                decoration: BoxDecoration(
                                                  borderRadius: BorderRadius.circular(30),
                                                  boxShadow: [
                                                    BoxShadow(
                                                      color: (hasArt ? Colors.black : accent)
                                                          .withAlpha(isPlaying ? 148 : 80),
                                                      blurRadius: isPlaying ? 42 : 22,
                                                      spreadRadius: -10,
                                                      offset: const Offset(0, 20),
                                                    ),
                                                  ],
                                                ),
                                                child: ClipRRect(
                                                  borderRadius: BorderRadius.circular(30),
                                                  child: Stack(
                                                    fit: StackFit.expand,
                                                    children: [
                                                      if (hasNetArt)
                                                        Image.network(
                                                          netArtUrl,
                                                          fit: BoxFit.cover,
                                                          gaplessPlayback: true,
                                                          errorBuilder: (_, __, ___) => _ArtFallback(accent: accent),
                                                        )
                                                      else if (hasLocalArt)
                                                        Image.file(
                                                          File(_artPath!),
                                                          fit: BoxFit.cover,
                                                          cacheWidth: 720,
                                                          gaplessPlayback: true,
                                                          errorBuilder: (_, __, ___) => _ArtFallback(accent: accent),
                                                        )
                                                      else
                                                        _ArtFallback(accent: accent),
                                                      // Subtle glass rim
                                                      IgnorePointer(
                                                        child: DecoratedBox(
                                                          decoration: BoxDecoration(
                                                            borderRadius: BorderRadius.circular(30),
                                                            border: Border.all(color: Colors.white.withAlpha(76), width: 0.75),
                                                          ),
                                                        ),
                                                      ),
                                                      // Bottom-right live waveform / buffering pill
                                                      Positioned(
                                                        right: 12,
                                                        bottom: 12,
                                                        child: Container(
                                                          padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 6),
                                                          decoration: BoxDecoration(
                                                            color: const Color(0xFF0A0D16).withAlpha(188),
                                                            borderRadius: BorderRadius.circular(99),
                                                            border: Border.all(color: Colors.white.withAlpha(60), width: 0.75),
                                                          ),
                                                          child: (isBuffering && !isPlaying)
                                                              ? Row(
                                                                  mainAxisSize: MainAxisSize.min,
                                                                  children: [
                                                                    SizedBox(
                                                                      width: 11,
                                                                      height: 11,
                                                                      child: CircularProgressIndicator(
                                                                        strokeWidth: 1.8,
                                                                        color: Colors.white.withAlpha(235),
                                                                      ),
                                                                    ),
                                                                    const SizedBox(width: 6),
                                                                    Text(
                                                                      'Buffering…',
                                                                      style: TextStyle(
                                                                        color: Colors.white.withAlpha(235),
                                                                        fontSize: 11,
                                                                        fontWeight: FontWeight.w600,
                                                                      ),
                                                                    ),
                                                                  ],
                                                                )
                                                              : _AudioWaveBars(playing: isPlaying, color: Colors.white),
                                                        ),
                                                      ),
                                                    ],
                                                  ),
                                                ),
                                              );
                                            },
                                          ),
                                        ),
                                      ),

                                      if (hasError) ...[
                                        const SizedBox(height: 12),
                                        Container(
                                          padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
                                          decoration: BoxDecoration(
                                            color: const Color(0xFF1A1218).withAlpha(215),
                                            borderRadius: BorderRadius.circular(16),
                                            border: Border.all(color: Colors.redAccent.withAlpha(110), width: 0.9),
                                          ),
                                          child: Row(
                                            children: [
                                              Expanded(
                                                child: Text(
                                                  st.errorMessage.isNotEmpty
                                                      ? st.errorMessage
                                                      : 'Audio stream unavailable',
                                                  maxLines: 2,
                                                  overflow: TextOverflow.ellipsis,
                                                  style: TextStyle(
                                                    color: Colors.white.withAlpha(230),
                                                    fontSize: 12,
                                                    fontWeight: FontWeight.w500,
                                                  ),
                                                ),
                                              ),
                                              const SizedBox(width: 8),
                                              GlowPress(
                                                radius: 99,
                                                onTap: () {
                                                  AurexHaptics.tap();
                                                  if (st.uri.startsWith('http://') || st.uri.startsWith('https://')) {
                                                    unawaited(ctrl.recoverFailedOnlineAudio(st.uri, manual: true));
                                                  } else {
                                                    unawaited(NativeBridge.audioToggle());
                                                  }
                                                },
                                                child: Container(
                                                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                                                  decoration: BoxDecoration(
                                                    color: accent.withAlpha(220),
                                                    borderRadius: BorderRadius.circular(99),
                                                  ),
                                                  child: const Text(
                                                    'Retry',
                                                    style: TextStyle(
                                                      color: Colors.white,
                                                      fontSize: 11.5,
                                                      fontWeight: FontWeight.w700,
                                                    ),
                                                  ),
                                                ),
                                              ),
                                              if (errorPageUrl.startsWith('http')) ...[
                                                const SizedBox(width: 6),
                                                GlowPress(
                                                  radius: 99,
                                                  onTap: () {
                                                    AurexHaptics.tap();
                                                    ctrl.openNewTab(url: errorPageUrl, incognito: false, select: true);
                                                    Navigator.of(context).maybePop();
                                                  },
                                                  child: Container(
                                                    padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                                                    decoration: BoxDecoration(
                                                      color: Colors.white.withAlpha(26),
                                                      borderRadius: BorderRadius.circular(99),
                                                      border: Border.all(color: Colors.white.withAlpha(55), width: 0.7),
                                                    ),
                                                    child: const Text(
                                                      'Browser',
                                                      style: TextStyle(
                                                        color: Colors.white,
                                                        fontSize: 11.5,
                                                        fontWeight: FontWeight.w600,
                                                      ),
                                                    ),
                                                  ),
                                                ),
                                              ],
                                            ],
                                          ),
                                        ),
                                      ],

                                      const Spacer(),

                                      // 3. Track Title + Artist + Favorite Heart + Queue Position Pill
                                      Row(
                                        crossAxisAlignment: CrossAxisAlignment.center,
                                        children: [
                                          Expanded(
                                            child: Column(
                                              crossAxisAlignment: CrossAxisAlignment.start,
                                              children: [
                                                Text(
                                                  displayTitle,
                                                  style: TextStyle(
                                                    color: p.textPrimary,
                                                    fontSize: 21,
                                                    fontWeight: FontWeight.w700,
                                                    letterSpacing: -0.45,
                                                  ),
                                                  maxLines: 2,
                                                  overflow: TextOverflow.ellipsis,
                                                ),
                                                const SizedBox(height: 3),
                                                Text(
                                                  displayArtist,
                                                  style: TextStyle(color: Colors.white.withAlpha(184), fontSize: 14.5, fontWeight: FontWeight.w500),
                                                  maxLines: 1,
                                                  overflow: TextOverflow.ellipsis,
                                                ),
                                              ],
                                            ),
                                          ),
                                          if (favKey.isNotEmpty) ...[
                                            const SizedBox(width: 8),
                                            GlowPress(
                                              onTap: () {
                                                AurexHaptics.toggle(!isFav);
                                                ctrl.toggleFavoriteMedia(favKey);
                                              },
                                              radius: 20,
                                              child: SizedBox(
                                                width: 40,
                                                height: 40,
                                                child: Center(
                                                  child: AnimatedScale(
                                                    scale: isFav ? 1.12 : 1.0,
                                                    duration: AurexMotion.fast,
                                                    curve: AurexMotion.easeApple,
                                                    child: AppleIcon(
                                                      isFav ? AppleIcons.favorite : AppleIcons.favoriteBorder,
                                                      size: 22,
                                                      color: isFav ? accent : Colors.white.withAlpha(196),
                                                    ),
                                                  ),
                                                ),
                                              ),
                                            ),
                                          ],
                                          if (!isWeb && st.queue.length > 1) ...[
                                            const SizedBox(width: 6),
                                            GlowPress(
                                              onTap: () => _showQueueSheet(context, p),
                                              radius: 99,
                                              child: Container(
                                                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
                                                decoration: BoxDecoration(
                                                  color: Colors.white.withAlpha(30),
                                                  borderRadius: BorderRadius.circular(99),
                                                ),
                                                child: Text(
                                                  '${st.index + 1} / ${st.queue.length}',
                                                  style: const TextStyle(
                                                    color: Colors.white,
                                                    fontSize: 12,
                                                    fontWeight: FontWeight.w600,
                                                    fontFeatures: [FontFeature.tabularFigures()],
                                                  ),
                                                ),
                                              ),
                                            ),
                                          ],
                                        ],
                                      ),

                                      const SizedBox(height: 12),

                                      // 4. Unified Video-Player Liquid Glass Scrubber + Tappable Elapsed / Remaining Timestamps
                                      AurexPlayerScrubber(
                                        fraction: rawDurMs > 0 ? (posMs / durMs).clamp(0.0, 1.0) : 0.0,
                                        accent: accent,
                                        onScrubStart: () {},
                                        onScrub: (f) => setState(() => _dragPosMs = f * durMs),
                                        onScrubEnd: (f) {
                                          final targetMs = (f * durMs).round();
                                          setState(() => _dragPosMs = null);
                                          if (isWeb) {
                                            _webMediaControl('seekTo', value: targetMs / 1000.0);
                                          } else {
                                            NativeBridge.audioSeekTo(targetMs);
                                          }
                                        },
                                      ),
                                      Padding(
                                        padding: const EdgeInsets.symmetric(horizontal: 10),
                                        child: Row(
                                          mainAxisAlignment: MainAxisAlignment.spaceBetween,
                                          children: [
                                            Text(
                                              formatPlayerDurationMs(posMs.round()),
                                              style: TextStyle(
                                                color: Colors.white.withAlpha(220),
                                                fontSize: 12,
                                                fontWeight: FontWeight.w600,
                                                fontFeatures: const [FontFeature.tabularFigures()],
                                              ),
                                            ),
                                            GestureDetector(
                                              behavior: HitTestBehavior.opaque,
                                              onTap: () {
                                                AurexHaptics.tick();
                                                setState(() => _showRemaining = !_showRemaining);
                                              },
                                              child: Text(
                                                rawDurMs > 0
                                                    ? (_showRemaining
                                                        ? '-${formatPlayerDurationMs(remMs)}'
                                                        : formatPlayerDurationMs(rawDurMs))
                                                    : '--:--',
                                                style: TextStyle(
                                                  color: Colors.white.withAlpha(186),
                                                  fontSize: 12,
                                                  fontWeight: FontWeight.w600,
                                                  fontFeatures: const [FontFeature.tabularFigures()],
                                                ),
                                              ),
                                            ),
                                          ],
                                        ),
                                      ),

                                      const SizedBox(height: 16),

                                      // 5. Unified Video-Player Liquid Glass Transport: Prev | -10s | PlayPauseDisc | +10s | Next
                                      Row(
                                        mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                                        children: [
                                          AurexLiquidPlayerOrb(
                                            size: 44,
                                            tooltip: 'Previous',
                                            onTap: () {
                                              AurexHaptics.tick();
                                              if (isWeb) {
                                                _webMediaControl('prev');
                                              } else {
                                                NativeBridge.audioPrevious();
                                              }
                                            },
                                            child: const AppleIcon(AppleIcons.skipPrevious, size: 22, color: Colors.white),
                                          ),
                                          AurexLiquidPlayerOrb(
                                            size: 44,
                                            tooltip: 'Rewind ${skipSec}s',
                                            onTap: () {
                                              AurexHaptics.tick();
                                              final targetMs = (rawPosMs - skipMs).clamp(0, rawDurMs > 0 ? rawDurMs : 1 << 30);
                                              if (isWeb) {
                                                _webMediaControl('seekTo', value: targetMs / 1000.0);
                                              } else {
                                                NativeBridge.audioSeekTo(targetMs);
                                              }
                                            },
                                            child: Row(
                                              mainAxisAlignment: MainAxisAlignment.center,
                                              children: [
                                                AppleIcon(AppleIcons.arrowBack, size: 11, color: Colors.white.withAlpha(224)),
                                                Text(
                                                  '$skipSec',
                                                  style: const TextStyle(
                                                    color: Colors.white,
                                                    fontSize: 12.5,
                                                    fontWeight: FontWeight.w700,
                                                    fontFeatures: [FontFeature.tabularFigures()],
                                                  ),
                                                ),
                                              ],
                                            ),
                                          ),
                                          AurexLiquidPlayPauseDisc(
                                            playing: isPlaying,
                                            diameter: 70,
                                            onTap: () {
                                              if (isWeb) {
                                                _webMediaControl(isPlaying ? 'pause' : 'play');
                                              } else {
                                                NativeBridge.audioToggle();
                                              }
                                            },
                                          ),
                                          AurexLiquidPlayerOrb(
                                            size: 44,
                                            tooltip: 'Forward ${skipSec}s',
                                            onTap: () {
                                              AurexHaptics.tick();
                                              final maxDur = rawDurMs > 0 ? rawDurMs : (rawPosMs + skipMs);
                                              final targetMs = (rawPosMs + skipMs).clamp(0, maxDur);
                                              if (isWeb) {
                                                _webMediaControl('seekTo', value: targetMs / 1000.0);
                                              } else {
                                                NativeBridge.audioSeekTo(targetMs);
                                              }
                                            },
                                            child: Row(
                                              mainAxisAlignment: MainAxisAlignment.center,
                                              children: [
                                                Text(
                                                  '$skipSec',
                                                  style: const TextStyle(
                                                    color: Colors.white,
                                                    fontSize: 12.5,
                                                    fontWeight: FontWeight.w700,
                                                    fontFeatures: [FontFeature.tabularFigures()],
                                                  ),
                                                ),
                                                AppleIcon(AppleIcons.arrowForward, size: 11, color: Colors.white.withAlpha(224)),
                                              ],
                                            ),
                                          ),
                                          AurexLiquidPlayerOrb(
                                            size: 44,
                                            tooltip: 'Next',
                                            onTap: () {
                                              AurexHaptics.tick();
                                              if (isWeb) {
                                                _webMediaControl('next');
                                              } else {
                                                NativeBridge.audioNext();
                                              }
                                            },
                                            child: AppleIcon(
                                              AppleIcons.skipNext,
                                              size: 22,
                                              color: (isWeb || st.queue.length > 1) ? Colors.white : Colors.white.withAlpha(90),
                                            ),
                                          ),
                                        ],
                                      ),

                                      const SizedBox(height: 20),

                                      // 6. Bottom Universal Frosted Glass Action Dock (Shuffle | Repeat | Speed | Sleep | Queue)
                                      GlassSurface(
                                        radius: kCardRadius,
                                        variant: GlassVariant.bar,
                                        padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 6),
                                        child: Row(
                                          children: [
                                            if (!isWeb)
                                              Expanded(
                                                child: _AudioDockBtn(
                                                  icon: AppleIcons.shuffle,
                                                  label: ctrl.t('Shuffle'),
                                                  active: st.shuffle,
                                                  accent: accent,
                                                  onTap: () {
                                                    AurexHaptics.toggle(!st.shuffle);
                                                    NativeBridge.audioToggleShuffle();
                                                  },
                                                ),
                                              ),
                                            if (!isWeb)
                                              Expanded(
                                                child: _AudioDockBtn(
                                                  icon: AppleIcons.repeat,
                                                  label: st.repeatMode == 1 ? 'Repeat 1' : ctrl.t('Repeat'),
                                                  active: st.repeatMode > 0,
                                                  accent: accent,
                                                  onTap: () {
                                                    AurexHaptics.tick();
                                                    NativeBridge.audioCycleRepeat();
                                                  },
                                                ),
                                              ),
                                            Expanded(
                                              child: _AudioDockBtn(
                                                icon: AppleIcons.speed,
                                                label: speedLabel,
                                                active: (curSpeed - 1.0).abs() > 0.04,
                                                accent: accent,
                                                onTap: () => _showSpeedSheet(context, p),
                                              ),
                                            ),
                                            Expanded(
                                              child: _AudioDockBtn(
                                                icon: AppleIcons.bedtime,
                                                label: sleepLabel,
                                                active: sleepActive,
                                                accent: accent,
                                                onTap: () => _showSleepSheet(context),
                                              ),
                                            ),
                                            if (!isWeb && st.queue.length > 1)
                                              Expanded(
                                                child: _AudioDockBtn(
                                                  icon: AppleIcons.queueMusic,
                                                  label: ctrl.t('Queue'),
                                                  active: false,
                                                  accent: accent,
                                                  onTap: () => _showQueueSheet(context, p),
                                                ),
                                              ),
                                          ],
                                        ),
                                      ),
                                    ],
                                  ),
                          ),
                        ],
                      ),
                    ),
                  ),
                ),
                  ),
                ),
              );
            },
          );
        },
      ),
    );
  }
}

class _ArtFallback extends StatelessWidget {
  final Color accent;
  const _ArtFallback({required this.accent});

  @override
  Widget build(BuildContext context) {
    return Container(
      decoration: BoxDecoration(
        gradient: RadialGradient(
          center: Alignment.center,
          radius: 0.9,
          colors: [
            accent.withAlpha(96),
            const Color(0xFF1F2638),
            const Color(0xFF121622),
          ],
        ),
      ),
      child: Center(
        child: Container(
          width: 112,
          height: 112,
          decoration: BoxDecoration(
            shape: BoxShape.circle,
            color: Colors.white.withAlpha(20),
            border: Border.all(color: Colors.white.withAlpha(56), width: 1.0),
          ),
          alignment: Alignment.center,
          child: AppleIcon(AppleIcons.musicNote, color: Colors.white.withAlpha(235), size: 52),
        ),
      ),
    );
  }
}

class _AudioDockBtn extends StatelessWidget {
  final AppleIconData icon;
  final String label;
  final bool active;
  final Color accent;
  final VoidCallback onTap;

  const _AudioDockBtn({
    required this.icon,
    required this.label,
    required this.active,
    required this.accent,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final tint = active ? accent : Colors.white.withAlpha(228);
    return GlowPress(
      onTap: onTap,
      radius: 16,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 8),
        decoration: active
            ? BoxDecoration(
                color: accent.withAlpha(46),
                borderRadius: BorderRadius.circular(16),
              )
            : null,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            AppleIcon(icon, size: 19, color: tint),
            const SizedBox(height: 4),
            Text(
              label,
              style: TextStyle(
                color: tint,
                fontSize: 10.5,
                fontWeight: active ? FontWeight.w700 : FontWeight.w500,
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

class _AudioWaveBars extends StatefulWidget {
  final bool playing;
  final Color color;
  const _AudioWaveBars({required this.playing, required this.color});

  @override
  State<_AudioWaveBars> createState() => _AudioWaveBarsState();
}

class _AudioWaveBarsState extends State<_AudioWaveBars> with SingleTickerProviderStateMixin {
  late final AnimationController _ac;

  @override
  void initState() {
    super.initState();
    _ac = AnimationController(vsync: this, duration: const Duration(milliseconds: 680));
    if (widget.playing && !AurexPerfTier.instance.reducedMotion) {
      _ac.repeat(reverse: true);
    }
  }

  @override
  void didUpdateWidget(covariant _AudioWaveBars oldWidget) {
    super.didUpdateWidget(oldWidget);
    final shouldAnim = widget.playing && !AurexPerfTier.instance.reducedMotion;
    if (shouldAnim && !_ac.isAnimating) {
      _ac.repeat(reverse: true);
    } else if (!shouldAnim && _ac.isAnimating) {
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
        final v = widget.playing ? _ac.value : 0.15;
        final hs = [
          4.0 + 10.0 * v,
          4.0 + 12.0 * (1.0 - (v - 0.5).abs() * 2.0),
          4.0 + 9.0 * (1.0 - v),
          4.0 + 11.0 * ((v + 0.3) % 1.0),
        ];
        return SizedBox(
          height: 14,
          child: Row(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.center,
            children: hs
                .map((h) => Container(
                      width: 2.5,
                      height: h,
                      margin: const EdgeInsets.symmetric(horizontal: 1.4),
                      decoration: BoxDecoration(
                        color: widget.color.withAlpha(widget.playing ? 235 : 140),
                        borderRadius: BorderRadius.circular(99),
                      ),
                    ))
                .toList(),
          ),
        );
      },
    );
  }
}

/// Floating Mini Audio Player Pill with real embedded album art + live progress bar.
class MiniAudioPlayerBar extends StatefulWidget {
  final BrowserController ctrl;
  final VoidCallback? onOpenFullPlayer;
  const MiniAudioPlayerBar({super.key, required this.ctrl, this.onOpenFullPlayer});

  @override
  State<MiniAudioPlayerBar> createState() => _MiniAudioPlayerBarState();
}

class _MiniAudioPlayerBarState extends State<MiniAudioPlayerBar> {
  String _artUri = '';
  String? _artPath;

  void _ensureArt(String uri) {
    if (uri.isEmpty || uri == _artUri) return;
    _artUri = uri;
    final cached = NativeBridge.getCachedMediaThumbSync(uri, isVideo: false);
    if (cached != null) {
      _artPath = cached.isNotEmpty ? cached : null;
      return;
    }
    _artPath = null;
    NativeBridge.getMediaThumb(uri, isVideo: false).then((path) {
      if (!mounted || _artUri != uri) return;
      if (path != null && path.isNotEmpty && path != _artPath) {
        setState(() => _artPath = path);
      }
    });
  }

  static String _fmtMs(int ms) {
    final total = (ms / 1000).floor().clamp(0, 359999);
    final h = total ~/ 3600;
    final m = (total % 3600) ~/ 60;
    final s = total % 60;
    if (h > 0) {
      return '$h:${m.toString().padLeft(2, '0')}:${s.toString().padLeft(2, '0')}';
    }
    return '$m:${s.toString().padLeft(2, '0')}';
  }

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<AudioPlayerState>(
      valueListenable: widget.ctrl.audioStateNotifier,
      builder: (context, st, _) {
        if (!st.active) return const SizedBox.shrink();
        final p = AurexPalette.of(context);
        final accent = widget.ctrl.accentColor;
        final track = (st.index >= 0 && st.index < st.queue.length) ? st.queue[st.index] : null;
        if (track != null) _ensureArt(track.uri);
        final hasDuration = st.durationMs > 0;
        final progress = hasDuration ? (st.positionMs / st.durationMs).clamp(0.0, 1.0) : 0.0;
        final netArtUrl = track != null ? (widget.ctrl.nativeAudioMetaFor(track.uri)?.thumbnailUrl ?? '') : '';
        final hasNetArt = netArtUrl.isNotEmpty;
        final hasArt = _artPath != null && _artPath!.isNotEmpty;
        final playing = st.playing;
        final subtitle = st.hasError
            ? 'Playback failed · tap to retry'
            : (st.buffering && !playing
                ? 'Buffering…'
                : (st.artist.isNotEmpty ? st.artist : (playing ? 'Now Playing' : 'Paused')));

        Widget artFallback() => Container(
              width: 44,
              height: 44,
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(11.6),
                gradient: LinearGradient(
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                  colors: [
                    accent.withAlpha(225),
                    Color.lerp(accent, const Color(0xFF1A1626), 0.58)!,
                  ],
                ),
              ),
              alignment: Alignment.center,
              child: AppleIcon(
                playing ? AppleIcons.audiotrack : AppleIcons.musicNote,
                size: 20,
                color: Colors.white.withAlpha(240),
              ),
            );

        Widget artworkWidget = hasNetArt
            ? ClipRRect(
                borderRadius: BorderRadius.circular(11.6),
                child: Image.network(
                  netArtUrl,
                  width: 44,
                  height: 44,
                  cacheWidth: 132,
                  cacheHeight: 132,
                  fit: BoxFit.cover,
                  gaplessPlayback: true,
                  errorBuilder: (_, __, ___) => artFallback(),
                ),
              )
            : hasArt
                ? ClipRRect(
                    borderRadius: BorderRadius.circular(11.6),
                    child: Image.file(
                      File(_artPath!),
                      width: 44,
                      height: 44,
                      fit: BoxFit.cover,
                      cacheWidth: 128,
                      gaplessPlayback: true,
                      errorBuilder: (_, __, ___) => artFallback(),
                    ),
                  )
                : artFallback();

        return Dismissible(
          key: ValueKey('mini_audio_bar_${st.uri}'),
          direction: DismissDirection.horizontal,
          onDismissed: (_) {
            AurexHaptics.windowClose();
            NativeBridge.audioStop();
            MediaCoordinator.instance.releaseIfOwner(MediaOwner.audioEngine);
          },
          child: RepaintBoundary(
            child: GlassSurface(
              radius: 24,
              variant: GlassVariant.bar,
              padding: EdgeInsets.zero,
              child: ClipRRect(
                borderRadius: BorderRadius.circular(24),
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.centerLeft,
                      end: Alignment.centerRight,
                      colors: [
                        accent.withAlpha(playing ? (p.dark ? 42 : 28) : (p.dark ? 18 : 12)),
                        Colors.transparent,
                      ],
                      stops: const [0.0, 0.65],
                    ),
                  ),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Padding(
                        padding: const EdgeInsets.fromLTRB(8, 7, 8, 7),
                        child: Row(
                          children: [
                            Expanded(
                              child: GestureDetector(
                                behavior: HitTestBehavior.opaque,
                                onTap: () {
                                  AurexHaptics.windowOpen();
                                  if (widget.onOpenFullPlayer != null) {
                                    widget.onOpenFullPlayer!();
                                  } else {
                                    Navigator.push(context, AurexPageRoute.push(AudioPlayerScreen(ctrl: widget.ctrl)));
                                  }
                                },
                                child: Row(
                                  children: [
                                    Container(
                                      decoration: BoxDecoration(
                                        borderRadius: BorderRadius.circular(12),
                                        border: Border.all(
                                          color: playing
                                              ? accent.withAlpha(p.dark ? 150 : 120)
                                              : Colors.white.withAlpha(p.dark ? 28 : 55),
                                          width: playing ? 1.2 : 0.7,
                                        ),
                                      ),
                                      child: artworkWidget,
                                    ),
                                    const SizedBox(width: 11),
                                    Expanded(
                                      child: Column(
                                        crossAxisAlignment: CrossAxisAlignment.start,
                                        mainAxisSize: MainAxisSize.min,
                                        children: [
                                          Text(
                                            st.title.isNotEmpty ? st.title : 'Audio Track',
                                            style: TextStyle(
                                              color: p.textPrimary,
                                              fontSize: 13.5,
                                              fontWeight: FontWeight.w700,
                                              letterSpacing: -0.25,
                                              height: 1.18,
                                              decoration: TextDecoration.none,
                                            ),
                                            maxLines: 1,
                                            overflow: TextOverflow.ellipsis,
                                          ),
                                          const SizedBox(height: 3),
                                          Row(
                                            children: [
                                              Container(
                                                width: 6,
                                                height: 6,
                                                decoration: BoxDecoration(
                                                  shape: BoxShape.circle,
                                                  color: playing
                                                      ? accent
                                                      : p.textSecondary.withAlpha(140),
                                                ),
                                              ),
                                              const SizedBox(width: 5),
                                              Flexible(
                                                child: Text(
                                                  subtitle,
                                                  style: TextStyle(
                                                    color: playing
                                                        ? accent.withAlpha(240)
                                                        : p.textSecondary,
                                                    fontSize: 11.0,
                                                    fontWeight: FontWeight.w600,
                                                    height: 1.1,
                                                    decoration: TextDecoration.none,
                                                  ),
                                                  maxLines: 1,
                                                  overflow: TextOverflow.ellipsis,
                                                ),
                                              ),
                                              if (hasDuration)
                                                Text(
                                                  ' · ${_fmtMs(st.positionMs)} / ${_fmtMs(st.durationMs)}',
                                                  style: TextStyle(
                                                    color: p.textSecondary.withAlpha(210),
                                                    fontSize: 10.5,
                                                    fontWeight: FontWeight.w500,
                                                    height: 1.1,
                                                    fontFeatures: const [
                                                      FontFeature.tabularFigures(),
                                                    ],
                                                    decoration: TextDecoration.none,
                                                  ),
                                                  maxLines: 1,
                                                )
                                              else if (!playing)
                                                Text(
                                                  ' · Paused',
                                                  style: TextStyle(
                                                    color: p.textSecondary.withAlpha(190),
                                                    fontSize: 10.5,
                                                    fontWeight: FontWeight.w500,
                                                    height: 1.1,
                                                    decoration: TextDecoration.none,
                                                  ),
                                                  maxLines: 1,
                                                ),
                                            ],
                                          ),
                                        ],
                                      ),
                                    ),
                                  ],
                                ),
                              ),
                            ),
                            const SizedBox(width: 10),
                            GlassCircleButton(
                              icon: playing ? AppleIcons.pause : AppleIcons.playArrow,
                              semanticLabel: playing ? widget.ctrl.t('Pause') : widget.ctrl.t('Play'),
                              size: 40,
                              iconSize: 20,
                              accentFill: playing ? accent : null,
                              onTap: () {
                                AurexHaptics.tap();
                                NativeBridge.audioToggle();
                              },
                            ),
                            const SizedBox(width: 8),
                            GlassIconButton(
                              icon: AppleIcons.skipNext,
                              semanticLabel: widget.ctrl.t('Next'),
                              size: 36,
                              iconSize: 19,
                              onTap: () {
                                AurexHaptics.tap();
                                NativeBridge.audioNext();
                              },
                            ),
                          ],
                        ),
                      ),
                      if (hasDuration)
                        Padding(
                          padding: const EdgeInsets.fromLTRB(14, 0, 14, 5),
                          child: AurexMiniProgressBar(
                            progress: progress,
                            accent: accent,
                            trackColor: p.track.withAlpha(p.dark ? 115 : 88),
                            playing: playing,
                          ),
                        ),
                    ],
                  ),
                ),
              ),
            ),
          ),
        );
      },
    );
  }
}
