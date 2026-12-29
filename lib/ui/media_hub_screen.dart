import 'dart:async';
import 'dart:io';
import 'dart:typed_data';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/media_tools_engine.dart';
import '../core/engines/video_vault_engine.dart';
import '../core/extractors/image_extractor.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_logo.dart';
import '../theme/aurex_theme.dart';
import '../theme/drag_select.dart';
import '../theme/favicon_avatar.dart';
import '../theme/glass_fx.dart';
import '../theme/swipe_action_row.dart';
import 'audio_player_screen.dart';
import 'aurex_toolbar.dart';
import 'settings_screen.dart';
import 'video_player_screen.dart';

import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
class MediaHubScreen extends StatefulWidget {
  final BrowserController ctrl;
  final int initialTab;
  final bool standalone;

  const MediaHubScreen({super.key, required this.ctrl, this.initialTab = 0, this.standalone = false});

  @override
  State<MediaHubScreen> createState() => _MediaHubScreenState();
}

class _MediaHubScreenState extends State<MediaHubScreen> with WidgetsBindingObserver {
  static const Color _kVaultPurple = Color(0xFFBF5AF2);
  static const String _kFavoritesPlaylistId = '__favorites__';

  late int _tab; // 0 = Videos, 1 = Audio
  int _videoSection = 0; // 0 = Folders, 1 = All videos, 2 = Playlists
  int _audioSection = 0; // 0 = Folders, 1 = Songs, 2 = Playlists
  int _cwFilter = 0; // 0 = All, 1 = Online, 2 = Local
  int _clFilter = 0; // 0 = All, 1 = Online, 2 = Local

  String _selectedFolder = '';
  String _selectedPlaylistId = '';
  bool _viewingContinueWatching = false;
  bool _viewingContinueListening = false;
  bool _viewingVault = false;

  bool _searchOpen = false;
  String _query = '';
  final Set<String> _selectedKeys = {};
  final DragSelectController<String> _dragSelect = DragSelectController<String>();
  final ScrollController _vidScrollCtrl = ScrollController();
  final ScrollController _audScrollCtrl = ScrollController();
  final ScrollController _drillScrollCtrl = ScrollController();
  final ScrollController _cwScrollCtrl = ScrollController();
  final ScrollController _clScrollCtrl = ScrollController();
  final ScrollController _vaultScrollCtrl = ScrollController();
  final TextEditingController _searchCtrl = TextEditingController();
  final FocusNode _searchFocus = FocusNode();


  // Discreet Long-Pull Down Private Video Vault gesture state
  double _vaultPullPx = 0.0;
  bool _vaultPullArmed = false;
  static const double _kVaultPullTriggerPx = 84.0;

  bool get _selecting => _selectedKeys.isNotEmpty;

  bool get _isDrilledIn =>
      _viewingVault ||
      _viewingContinueWatching ||
      _viewingContinueListening ||
      _selectedFolder.isNotEmpty ||
      _selectedPlaylistId.isNotEmpty;

  void _onCtrlChanged() {
    if (!mounted || !widget.standalone) return;
    final ctrl = widget.ctrl;
    if (ctrl.pendingVideoPlayer != null) {
      final vReq = ctrl.pendingVideoPlayer!;
      ctrl.pendingVideoPlayer = null;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted) return;
        FocusManager.instance.primaryFocus?.unfocus();
        Navigator.push<void>(
          context,
          AurexPageRoute.player<void>(
            VideoPlayerScreen(ctrl: ctrl, request: vReq),
          ),
        ).then((_) {
          if (ctrl.returnToWebAppOnPlayerClose) {
            ctrl.returnToWebAppOnPlayerClose = false;
            unawaited(NativeBridge.returnFromStandalonePlayer());
          }
        });
      });
    }
    if (ctrl.pendingOpenAudioPlayer) {
      ctrl.pendingOpenAudioPlayer = false;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (!mounted) return;
        FocusManager.instance.primaryFocus?.unfocus();
        Navigator.push<void>(
          context,
          AurexPageRoute.push<void>(
            AudioPlayerScreen(ctrl: ctrl),
          ),
        );
      });
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted) {
      widget.ctrl.refreshMediaHub();
      unawaited(widget.ctrl.prewarmContinueWatching());
    }
  }

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    widget.ctrl.addListener(_onCtrlChanged);
    if (widget.initialTab == 1) {
      _tab = 1;
    } else if (widget.initialTab == 2) {
      _tab = 0;
      _viewingContinueWatching = true;
    } else if (widget.initialTab == 3) {
      _tab = 0;
      _viewingVault = true;
    } else {
      _tab = 0;
    }
    WidgetsBinding.instance.addPostFrameCallback((_) async {
      widget.ctrl.refreshMediaHub();
      unawaited(widget.ctrl.prewarmContinueWatching());
      if (_viewingVault && !widget.ctrl.vaultUnlocked) {
        await widget.ctrl.unlockVideoVault();
      }
    });
  }

  @override
  void dispose() {
    widget.ctrl.removeListener(_onCtrlChanged);
    WidgetsBinding.instance.removeObserver(this);
    if (widget.ctrl.pendingVideoPlayer == null) {
      unawaited(NativeBridge.releasePrewarmedPlayer());
    }
    _dragSelect.dispose();
    _vidScrollCtrl.dispose();
    _audScrollCtrl.dispose();
    _drillScrollCtrl.dispose();
    _cwScrollCtrl.dispose();
    _clScrollCtrl.dispose();
    _vaultScrollCtrl.dispose();
    _searchCtrl.dispose();
    _searchFocus.dispose();
    if (widget.ctrl.vaultUnlocked) {
      widget.ctrl.lockVideoVault();
    }
    super.dispose();
  }

  void _clearSelection() {
    if (_selectedKeys.isNotEmpty) setState(() => _selectedKeys.clear());
  }

  void _toggleSelectKey(String key) {
    AurexHaptics.tick();
    setState(() {
      if (_selectedKeys.contains(key)) {
        _selectedKeys.remove(key);
      } else {
        _selectedKeys.add(key);
      }
    });
  }

  void _startDragSelect(String key) {
    final pre = Set<String>.from(_selectedKeys);
    final adding = !_selectedKeys.contains(key);
    setState(() {
      if (adding) {
        _selectedKeys.add(key);
      } else {
        _selectedKeys.remove(key);
      }
    });
    _dragSelect.startStroke(key, adding: adding, preStrokeSelected: pre);
  }

  void _applyDragSelect(String key, bool select) {
    setState(() {
      if (select) {
        _selectedKeys.add(key);
      } else {
        _selectedKeys.remove(key);
      }
    });
  }

  void _handleBack() {
    AurexHaptics.tick();
    if (_selecting) {
      _clearSelection();
      return;
    }
    if (_searchOpen) {
      _toggleSearch();
      return;
    }
    if (_viewingVault) {
      if (widget.ctrl.vaultUnlocked) widget.ctrl.lockVideoVault();
      setState(() => _viewingVault = false);
      return;
    }
    if (_viewingContinueWatching) {
      setState(() => _viewingContinueWatching = false);
      return;
    }
    if (_viewingContinueListening) {
      setState(() => _viewingContinueListening = false);
      return;
    }
    if (_selectedPlaylistId.isNotEmpty) {
      setState(() => _selectedPlaylistId = '');
      return;
    }
    if (_selectedFolder.isNotEmpty) {
      setState(() => _selectedFolder = '');
      return;
    }
    if (widget.standalone) {
      SystemNavigator.pop();
      return;
    }
    Navigator.pop(context);
  }

  void _toggleSearch() {
    AurexHaptics.tick();
    setState(() {
      _searchOpen = !_searchOpen;
      if (!_searchOpen) {
        _query = '';
        _searchCtrl.clear();
        _searchFocus.unfocus();
      } else {
        Future<void>.delayed(const Duration(milliseconds: 60), () {
          if (mounted && _searchOpen) _searchFocus.requestFocus();
        });
      }
    });
  }

  Future<void> _openVault() async {
    if (_viewingVault) return;
    AurexHaptics.windowOpen();
    setState(() {
      _viewingVault = true;
      _viewingContinueWatching = false;
      _viewingContinueListening = false;
      _selectedFolder = '';
      _selectedPlaylistId = '';
      _selectedKeys.clear();
      _vaultPullPx = 0.0;
      _vaultPullArmed = false;
    });
    if (!widget.ctrl.vaultUnlocked) {
      await widget.ctrl.unlockVideoVault();
    }
  }

  List<LocalMediaItem> _filterAndSort(List<LocalMediaItem> source, {bool applyFolder = true}) {
    final ctrl = widget.ctrl;
    final ql = _query.toLowerCase();
    final filtered = source.where((m) {
      if (applyFolder && _selectedFolder.isNotEmpty && m.folder != _selectedFolder) return false;
      if (ql.isNotEmpty) {
        return m.title.toLowerCase().contains(ql) ||
            m.folder.toLowerCase().contains(ql) ||
            m.artist.toLowerCase().contains(ql);
      }
      return true;
    }).toList();

    final asc = ctrl.mediaSortAsc;
    filtered.sort((a, b) {
      int cmp;
      switch (ctrl.mediaSortMode) {
        case 1:
          cmp = VideoVaultEngine.naturalCompare(a.title, b.title);
          break;
        case 2:
          cmp = a.sizeBytes.compareTo(b.sizeBytes);
          break;
        case 3:
          cmp = a.durationMs.compareTo(b.durationMs);
          break;
        default:
          cmp = a.dateSec.compareTo(b.dateSec);
      }
      return asc ? cmp : -cmp;
    });
    return filtered;
  }

  List<_FolderBucket> _buildFolders(List<LocalMediaItem> source) {
    final map = <String, List<LocalMediaItem>>{};
    for (final m in source) {
      (map[m.folder] ??= <LocalMediaItem>[]).add(m);
    }
    final ql = _query.toLowerCase();
    final buckets = <_FolderBucket>[];
    for (final e in map.entries) {
      if (ql.isNotEmpty && !e.key.toLowerCase().contains(ql)) continue;
      final list = e.value;
      var totalBytes = 0;
      var newestSec = 0;
      LocalMediaItem preview = list.first;
      for (final item in list) {
        totalBytes += item.sizeBytes;
        if (item.dateSec > newestSec) {
          newestSec = item.dateSec;
          preview = item;
        }
      }
      buckets.add(_FolderBucket(
        name: e.key,
        items: list,
        totalBytes: totalBytes,
        newestSec: newestSec,
        preview: preview,
      ));
    }
    final ctrl = widget.ctrl;
    final asc = ctrl.mediaSortAsc;
    buckets.sort((a, b) {
      int cmp;
      switch (ctrl.mediaSortMode) {
        case 1:
          cmp = VideoVaultEngine.naturalCompare(a.name, b.name);
          break;
        case 2:
          cmp = a.totalBytes.compareTo(b.totalBytes);
          break;
        default:
          cmp = a.newestSec.compareTo(b.newestSec);
      }
      return asc ? cmp : -cmp;
    });
    return buckets;
  }

  List<_ContinueEntry> _dedupeContinueEntries(BrowserController ctrl, List<_ContinueEntry> entries) {
    entries.sort((a, b) => b.sortAtMs.compareTo(a.sortAtMs));
    final seenUrlKeys = <String>{};
    final seenLocalUris = <String>{};
    final seenTitleDur = <(String, double)>[];
    final out = <_ContinueEntry>[];
    for (final e in entries) {
      if (e.isOnline) {
        final o = e.online!;
        final uKey = ctrl.canonicalWatchUrlKey(o.pageUrl);
        if (uKey.isNotEmpty && seenUrlKeys.contains(uKey)) continue;
        final tKey = ctrl.canonicalWatchTitleKey(o.title, fallbackUrl: o.pageUrl);
        final dupByTitle = tKey.isNotEmpty &&
            seenTitleDur.any((td) {
              if (td.$1 != tKey) return false;
              if (td.$2 <= 0 || o.durationSec <= 0) return true;
              final minD = td.$2 < o.durationSec ? td.$2 : o.durationSec;
              final tol = minD * 0.03 < 15.0 ? 15.0 : minD * 0.03;
              return (td.$2 - o.durationSec).abs() <= tol;
            });
        if (dupByTitle) continue;
        if (uKey.isNotEmpty) seenUrlKeys.add(uKey);
        if (tKey.isNotEmpty) seenTitleDur.add((tKey, o.durationSec));
        out.add(e);
      } else {
        final m = e.local!;
        if (!seenLocalUris.add(m.uri)) continue;
        final durSec = (e.localResume?.durMs ?? m.durationMs) / 1000.0;
        final tKey = ctrl.canonicalWatchTitleKey(m.title.isNotEmpty ? m.title : m.fileName);
        final dupByTitle = tKey.isNotEmpty &&
            seenTitleDur.any((td) {
              if (td.$1 != tKey) return false;
              if (td.$2 <= 0 || durSec <= 0) return true;
              final minD = td.$2 < durSec ? td.$2 : durSec;
              final tol = minD * 0.03 < 15.0 ? 15.0 : minD * 0.03;
              return (td.$2 - durSec).abs() <= tol;
            });
        if (dupByTitle) continue;
        if (tKey.isNotEmpty) seenTitleDur.add((tKey, durSec));
        out.add(e);
      }
    }
    return out;
  }

  List<_ContinueEntry> _buildContinueWatching(BrowserController ctrl) {
    final entries = <_ContinueEntry>[];
    for (final o in ctrl.onlineWatchHistory) {
      entries.add(_ContinueEntry.online(o));
    }
    for (final v in ctrl.localVideos) {
      final r = ctrl.resumeForLocalMedia(v);
      if (r != null) {
        entries.add(_ContinueEntry.local(v, r));
      }
    }
    return _dedupeContinueEntries(ctrl, entries);
  }

  List<_ContinueEntry> _buildContinueListening(BrowserController ctrl) {
    final entries = <_ContinueEntry>[];
    for (final o in ctrl.onlineAudioHistory) {
      entries.add(_ContinueEntry.online(o));
    }
    for (final a in ctrl.localAudios) {
      final r = ctrl.resumeForLocalMedia(a);
      if (r != null) {
        entries.add(_ContinueEntry.local(a, r));
      }
    }
    return _dedupeContinueEntries(ctrl, entries);
  }

  Future<void> _showSortSheet(Color accent) async {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    AurexHaptics.windowOpen();
    await showAurexModalSheet<void>(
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
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Center(child: SheetHandle()),
                Padding(
                  padding: const EdgeInsets.fromLTRB(6, 2, 6, 10),
                  child: Row(
                    children: [
                      Expanded(
                        child: Text(
                          'Sort media',
                          style: TextStyle(color: p.textPrimary, fontSize: 16.5, fontWeight: FontWeight.w700),
                        ),
                      ),
                      GlassPillButton(
                        text: ctrl.mediaSortAsc ? 'Ascending ↑' : 'Descending ↓',
                        accent: true,
                        accentColor: accent,
                        padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6),
                        onTap: () async {
                          await ctrl.setMediaSort(ctrl.mediaSortMode, ascending: !ctrl.mediaSortAsc);
                          if (ctx.mounted) Navigator.pop(ctx);
                        },
                      ),
                    ],
                  ),
                ),
                SettingsGroup(
                  nested: true,
                  dividerIndent: 14,
                  children: [
                    for (final opt in const [
                      (mode: 0, label: 'Date modified', sub: 'Newest or oldest first'),
                      (mode: 1, label: 'Name (A–Z)', sub: 'Smart numbering (Ep 2 before Ep 10)'),
                      (mode: 2, label: 'File size', sub: 'Largest or smallest first'),
                      (mode: 3, label: 'Duration', sub: 'Longest or shortest first'),
                    ])
                      SettingsRow(
                        title: opt.label,
                        subtitle: opt.sub,
                        trailing: ctrl.mediaSortMode == opt.mode
                            ? AppleIcon(AppleIcons.check, size: 16, color: accent)
                            : null,
                        onTap: () async {
                          await ctrl.setMediaSort(opt.mode);
                          if (ctx.mounted) Navigator.pop(ctx);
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

  void _openMediaSettings() {
    AurexHaptics.windowOpen();
    Navigator.push(
      context,
      AurexPageRoute.push(MediaSettingsScreen(ctrl: widget.ctrl)),
    );
  }

  Future<void> _showLocalItemActionsSheet(
    LocalMediaItem m, {
    required bool isVideo,
    required MediaPlaylist? activePl,
    required Color accent,
  }) async {
    final ctrl = widget.ctrl;
    final hasResume = ctrl.resumeForLocalMedia(m) != null;
    final isFav = ctrl.favoriteMediaUris.contains(m.uri);
    AurexHaptics.windowOpen();
    await showAurexModalSheet<void>(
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
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Center(child: SheetHandle()),
                Padding(
                  padding: const EdgeInsets.fromLTRB(8, 2, 8, 10),
                  child: Text(
                    m.title,
                    maxLines: 2,
                    overflow: TextOverflow.ellipsis,
                    style: TextStyle(color: AurexPalette.of(ctx).textPrimary, fontSize: 15, fontWeight: FontWeight.w700),
                  ),
                ),
                SettingsGroup(
                  nested: true,
                  children: [
                    if (isVideo) ...[
                      SettingsRow(
                        icon: AppleIcons.audiotrack,
                        iconColor: kMusicRed,
                        title: 'Play as audio',
                        onTap: () async {
                          Navigator.pop(ctx);
                          await ctrl.playLocalVideoAsAudio(m);
                          if (mounted) {
                            Navigator.push(context, AurexPageRoute.push(AudioPlayerScreen(ctrl: ctrl)));
                          }
                        },
                      ),
                      SettingsRow(
                        icon: AppleIcons.pictureInPictureAlt,
                        iconColor: accent,
                        title: 'Open in Mini-PiP',
                        onTap: () {
                          Navigator.pop(ctx);
                          ctrl.openInlineMiniPip(url: m.uri, title: m.title);
                          Navigator.pop(context);
                        },
                      ),
                    ],
                    SettingsRow(
                      icon: isFav ? AppleIcons.favorite : AppleIcons.favoriteBorder,
                      iconColor: kMusicRed,
                      title: isFav ? 'Remove from Favorites' : 'Add to Favorites',
                      onTap: () {
                        Navigator.pop(ctx);
                        ctrl.toggleFavoriteMedia(m.uri);
                      },
                    ),
                    SettingsRow(
                      icon: activePl != null ? AppleIcons.remove : AppleIcons.queueMusic,
                      iconColor: accent,
                      title: activePl != null ? 'Remove from "${activePl.name}"' : 'Add to playlist',
                      onTap: () {
                        Navigator.pop(ctx);
                        if (activePl != null) {
                          ctrl.toggleUriInMediaPlaylist(isVideo: isVideo, playlistId: activePl.id, uri: m.uri);
                        } else {
                          _showAddToPlaylistSheet(m);
                        }
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.share,
                      iconColor: const Color(0xFF0A84FF),
                      title: 'Share file',
                      onTap: () {
                        Navigator.pop(ctx);
                        ctrl.shareLocalMedia(m);
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.info,
                      iconColor: const Color(0xFF5AC8FA),
                      title: 'File details',
                      onTap: () {
                        Navigator.pop(ctx);
                        _showMediaInfoSheet(m, accent);
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.lock,
                      iconColor: _kVaultPurple,
                      title: 'Hide in Private Vault',
                      onTap: () {
                        Navigator.pop(ctx);
                        ctrl.hideLocalMediaToVault(m);
                      },
                    ),
                    if (hasResume)
                      SettingsRow(
                        icon: AppleIcons.refresh,
                        iconColor: const Color(0xFFFF9F0A),
                        title: 'Reset resume progress',
                        onTap: () {
                          Navigator.pop(ctx);
                          if (isVideo) {
                            ctrl.removeLocalContinueWatching(m.uri);
                          } else {
                            ctrl.removeLocalContinueListening(m.uri);
                          }
                        },
                      ),
                    SettingsRow(
                      icon: AppleIcons.delete,
                      iconColor: const Color(0xFFFF453A),
                      title: 'Delete',
                      destructive: true,
                      onTap: () {
                        Navigator.pop(ctx);
                        unawaited(_deleteLocalWithAccess([m]));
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

  Future<bool> _ensureAllFilesAccessOnce() async {
    final hasAccess = await NativeBridge.hasAllFilesAccess();
    if (hasAccess) return true;
    if (!mounted) return false;
    final ok = await showGlassConfirmDialog(
      context,
      title: 'Allow file management access?',
      message:
          'Grant All Files Access once so Aurex can delete and manage media instantly without asking every time.',
      confirmLabel: 'Allow once',
      cancelLabel: widget.ctrl.t('Cancel'),
    );
    if (ok) {
      await NativeBridge.openAllFilesAccessSettings();
    }
    return false;
  }

  Future<void> _deleteLocalWithAccess(List<LocalMediaItem> items) async {
    if (items.isEmpty) return;
    final hasAccess = await _ensureAllFilesAccessOnce();
    if (!hasAccess) return;
    await widget.ctrl.deleteLocalMediaBatch(items);
  }

  Future<void> _showVaultItemActionsSheet(VaultMediaItem item) async {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    await showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                const SheetHandle(),
                Padding(
                  padding: const EdgeInsets.fromLTRB(4, 2, 4, 10),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        item.title,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w700),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        [
                          if (item.durationMs > 0) formatDurationSec(item.durationMs / 1000.0),
                          formatBytes(item.sizeBytes),
                          'Private Vault',
                        ].join(' · '),
                        style: TextStyle(color: p.textSecondary, fontSize: 12),
                      ),
                    ],
                  ),
                ),
                SettingsGroup(
                  children: [
                    SettingsRow(
                      icon: AppleIcons.lockOpen,
                      iconColor: _kVaultPurple,
                      title: 'Restore to Gallery',
                      onTap: () {
                        Navigator.pop(ctx);
                        unawaited(ctrl.exportVaultItem(item));
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.share,
                      iconColor: _kVaultPurple,
                      title: 'Share',
                      onTap: () {
                        Navigator.pop(ctx);
                        unawaited(ctrl.shareVaultItem(item));
                      },
                    ),
                    SettingsRow(
                      icon: AppleIcons.delete,
                      iconColor: const Color(0xFFFF453A),
                      title: 'Delete',
                      destructive: true,
                      onTap: () {
                        Navigator.pop(ctx);
                        unawaited(ctrl.deleteVaultItem(item));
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

  Future<void> _showMediaInfoSheet(LocalMediaItem m, Color accent) async {
    final p = AurexPalette.of(context);
    final dt = m.dateSec > 0 ? DateTime.fromMillisecondsSinceEpoch(m.dateSec * 1000) : null;
    final dateStr = dt != null
        ? '${dt.year}-${dt.month.toString().padLeft(2, '0')}-${dt.day.toString().padLeft(2, '0')} ${dt.hour.toString().padLeft(2, '0')}:${dt.minute.toString().padLeft(2, '0')}'
        : 'Unknown';
    final rows = <(String, String)>[
      ('File name', m.fileName.isNotEmpty ? m.fileName : m.title),
      ('Folder', m.folder.isNotEmpty ? m.folder : 'Device storage'),
      if (m.isVideo && m.width > 0 && m.height > 0)
        ('Resolution', '${m.width} × ${m.height}${m.resTag.isNotEmpty ? ' (${m.resTag})' : ''}'),
      if (m.durationMs > 0) ('Duration', formatDurationSec(m.durationMs / 1000.0)),
      if (m.sizeBytes > 0) ('Size', formatBytes(m.sizeBytes)),
      if (m.mime.isNotEmpty) ('Format', m.mime),
      if (!m.isVideo && m.artist.isNotEmpty) ('Artist', m.artist),
      ('Modified', dateStr),
    ];
    AurexHaptics.windowOpen();
    await showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => SafeArea(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
          child: GlassSurface(
            radius: kSheetRadius,
            variant: GlassVariant.liquid,
            padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Center(child: SheetHandle()),
                AurexSectionHeader(title: 'File details', compact: true, accent: accent),
                const SizedBox(height: 8),
                SettingsGroup(
                  nested: true,
                  dividerIndent: 14,
                  children: [
                    for (final row in rows)
                      Padding(
                        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
                        child: Row(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            SizedBox(
                              width: 96,
                              child: Text(row.$1, style: TextStyle(color: p.textSecondary, fontSize: 13)),
                            ),
                            Expanded(
                              child: Text(
                                row.$2,
                                style: TextStyle(color: p.textPrimary, fontSize: 13.5, fontWeight: FontWeight.w500),
                                textAlign: TextAlign.end,
                              ),
                            ),
                          ],
                        ),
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

  Future<void> _showAddBatchToPlaylistSheet(List<LocalMediaItem> items, bool isVideo) async {
    final ctrl = widget.ctrl;
    final playlists = ctrl.playlistsFor(isVideo);
    if (playlists.isEmpty) {
      await _showCreatePlaylistDialog(isVideo);
      return;
    }
    final picked = await showGlassPickerSheet<String>(
      context,
      title: 'Add ${items.length} items to playlist',
      selected: '',
      accent: isVideo ? ctrl.accentColor : kMusicRed,
      options: [
        for (final pl in playlists)
          (value: pl.id, label: pl.name, subtitle: '${pl.uris.length} items'),
      ],
    );
    if (picked == null) return;
    final pl = playlists.cast<MediaPlaylist?>().firstWhere((e) => e?.id == picked, orElse: () => null);
    if (pl == null) return;
    var added = 0;
    for (final it in items) {
      if (!pl.uris.contains(it.uri)) {
        ctrl.toggleUriInMediaPlaylist(isVideo: isVideo, playlistId: pl.id, uri: it.uri);
        added++;
      }
    }
    if (added > 0) ctrl.notify('Added $added to "${pl.name}"');
    _clearSelection();
  }

  Future<void> _showCreatePlaylistDialog(bool isVideo) async {
    final ctrl = widget.ctrl;
    final name = await showGlassInputDialog(
      context,
      title: isVideo ? 'New Video Playlist' : 'New Audio Playlist',
      hint: 'Playlist name',
      confirmLabel: 'Create',
      cancelLabel: ctrl.t('Cancel'),
      accent: isVideo ? ctrl.accentColor : kMusicRed,
    );
    if (name != null && name.isNotEmpty) {
      ctrl.createMediaPlaylist(isVideo: isVideo, name: name);
    }
  }

  Future<void> _showManagePlaylistDialog(MediaPlaylist pl) async {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    final accent = pl.isVideo ? ctrl.accentColor : kMusicRed;
    final tc = TextEditingController(text: pl.name);

    AurexHaptics.windowOpen();
    await showAurexDialog<void>(
      context: context,
      builder: (ctx) => Center(
        child: Material(
          type: MaterialType.transparency,
          child: Padding(
            padding: const EdgeInsets.all(20),
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 336),
              child: GlassSurface(
                radius: kHeroRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.all(18),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('Edit Playlist', style: TextStyle(color: p.textPrimary, fontSize: 17, fontWeight: FontWeight.w700)),
                    const SizedBox(height: 12),
                    GlassSurface(
                      radius: 14,
                      variant: GlassVariant.nested,
                      useBlur: false,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                      child: TextField(
                        controller: tc,
                        autofocus: true,
                        style: TextStyle(color: p.textPrimary, fontSize: 14.5),
                        decoration: InputDecoration(
                          hintText: 'Playlist name',
                          hintStyle: TextStyle(color: p.textTertiary),
                          border: InputBorder.none,
                        ),
                      ),
                    ),
                    const SizedBox(height: 16),
                    Row(
                      children: [
                        GlassPillButton(
                          text: ctrl.t('Delete'),
                          accentColor: p.bad,
                          padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 9),
                          onTap: () {
                            ctrl.deleteMediaPlaylist(isVideo: pl.isVideo, id: pl.id);
                            if (_selectedPlaylistId == pl.id) setState(() => _selectedPlaylistId = '');
                            Navigator.pop(ctx);
                          },
                        ),
                        const Spacer(),
                        GlassPillButton(
                          text: ctrl.t('Cancel'),
                          padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 9),
                          onTap: () => Navigator.pop(ctx),
                        ),
                        const SizedBox(width: 8),
                        GlassPillButton(
                          text: ctrl.t('Save'),
                          accent: true,
                          accentColor: accent,
                          padding: const EdgeInsets.symmetric(horizontal: 15, vertical: 9),
                          onTap: () {
                            ctrl.renameMediaPlaylist(isVideo: pl.isVideo, id: pl.id, newName: tc.text);
                            Navigator.pop(ctx);
                          },
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );
    disposeAfterRouteExit([tc]);
  }

  Future<void> _showAddToPlaylistSheet(LocalMediaItem item) async {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    final accent = item.isVideo ? ctrl.accentColor : kMusicRed;

    AurexHaptics.windowOpen();
    await showAurexModalSheet<void>(
      context: context,
      builder: (ctx) => AnimatedBuilder(
        animation: ctrl,
        builder: (_, __) {
          final pls = ctrl.playlistsFor(item.isVideo);
          return SafeArea(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
              child: GlassSurface(
                radius: kSheetRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    const SheetHandle(),
                    AurexSectionHeader(
                      title: 'Add to Playlist',
                      compact: true,
                      accent: accent,
                      actionLabel: '+ New',
                      actionChevron: false,
                      onAction: () => _showCreatePlaylistDialog(item.isVideo),
                    ),
                    const SizedBox(height: 3),
                    Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 4),
                      child: Text(item.title, style: TextStyle(color: p.textSecondary, fontSize: 12), maxLines: 1, overflow: TextOverflow.ellipsis),
                    ),
                    const SizedBox(height: 10),
                    if (pls.isEmpty)
                      Padding(
                        padding: const EdgeInsets.symmetric(vertical: 16),
                        child: Text('No playlists yet. Tap + New to create one.', style: TextStyle(color: p.textSecondary, fontSize: 13)),
                      )
                    else
                      ConstrainedBox(
                        constraints: const BoxConstraints(maxHeight: 240),
                        child: GlassSurface(
                          radius: kNestedRadius,
                          variant: GlassVariant.nested,
                          useBlur: false,
                          child: ListView.separated(
                            shrinkWrap: pls.length <= 6,
                            itemCount: pls.length,
                            separatorBuilder: (_, __) => const GlassDivider(indent: 42),
                            itemBuilder: (_, i) {
                              final pl = pls[i];
                              final inPl = pl.uris.contains(item.uri);
                              return GlowPress(
                                radius: 12,
                                haptic: false,
                                onTap: () {
                                  AurexHaptics.tick();
                                  ctrl.toggleUriInMediaPlaylist(isVideo: item.isVideo, playlistId: pl.id, uri: item.uri);
                                },
                                child: Padding(
                                  padding: const EdgeInsets.symmetric(vertical: 10, horizontal: 12),
                                  child: Row(
                                    children: [
                                      SelectDot(selected: inPl, accent: accent, size: 20),
                                      const SizedBox(width: 11),
                                      Expanded(
                                        child: Column(
                                          crossAxisAlignment: CrossAxisAlignment.start,
                                          children: [
                                            Text(pl.name, style: TextStyle(color: p.textPrimary, fontSize: 14, fontWeight: FontWeight.w600)),
                                            Text('${pl.uris.length} items', style: TextStyle(color: p.textSecondary, fontSize: 11.5)),
                                          ],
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
                  ],
                ),
              ),
            ),
          );
        },
      ),
    );
  }

  (String title, String subtitle) _headerTitleAndSubtitle(BrowserController ctrl) {
    if (_viewingVault) {
      final cnt = ctrl.vaultItems.length;
      final sz = formatBytes(VideoVaultEngine.totalSizeBytes(ctrl.vaultItems));
      return (
        'Private Vault',
        ctrl.vaultUnlocked ? '$cnt hidden · $sz' : 'Locked',
      );
    }
    if (_viewingContinueWatching) {
      final total = _buildContinueWatching(ctrl).length;
      return ('Continue watching', '$total ${total == 1 ? "item" : "items"}');
    }
    if (_viewingContinueListening) {
      final total = _buildContinueListening(ctrl).length;
      return ('Continue listening', '$total ${total == 1 ? "item" : "items"}');
    }
    final isVideo = _tab == 0;
    final raw = isVideo ? ctrl.localVideos : ctrl.localAudios;
    if (_selectedFolder.isNotEmpty) {
      final inFolder = raw.where((m) => m.folder == _selectedFolder).toList();
      final totalBytes = inFolder.fold<int>(0, (s, m) => s + m.sizeBytes);
      final noun = isVideo ? (inFolder.length == 1 ? 'video' : 'videos') : (inFolder.length == 1 ? 'song' : 'songs');
      return (_selectedFolder, '${inFolder.length} $noun · ${formatBytes(totalBytes)}');
    }
    if (_selectedPlaylistId.isNotEmpty) {
      if (_selectedPlaylistId == _kFavoritesPlaylistId) {
        final favCount = raw.where((m) => ctrl.favoriteMediaUris.contains(m.uri)).length;
        final noun = isVideo ? (favCount == 1 ? 'video' : 'videos') : (favCount == 1 ? 'song' : 'songs');
        return ('Favorites', '$favCount $noun');
      }
      final pl = ctrl.playlistsFor(isVideo).cast<MediaPlaylist?>().firstWhere(
            (e) => e?.id == _selectedPlaylistId,
            orElse: () => null,
          );
      final cnt = pl?.uris.length ?? 0;
      return (pl?.name ?? 'Playlist', '$cnt ${cnt == 1 ? "item" : "items"}');
    }
    if (isVideo) {
      final folderCount = raw.map((m) => m.folder).toSet().length;
      return (
        'Aurex Player',
        '${raw.length} ${raw.length == 1 ? "video" : "videos"} · $folderCount ${folderCount == 1 ? "folder" : "folders"}',
      );
    } else {
      final plCount = ctrl.playlistsFor(false).length;
      return (
        'Aurex Player',
        '${raw.length} ${raw.length == 1 ? "song" : "songs"} · $plCount ${plCount == 1 ? "playlist" : "playlists"}',
      );
    }
  }

  List<String> _selectableKeysInCurrentView(BrowserController ctrl) {
    if (_viewingVault) {
      return VideoVaultEngine.filterAndSort(
        ctrl.vaultItems,
        query: _query,
        sortMode: ctrl.mediaSortMode,
        ascending: ctrl.mediaSortAsc,
      ).map((e) => e.id).toList();
    }
    if (_viewingContinueWatching) {
      return _filteredContinueEntries(ctrl, isAudio: false).map((e) => e.key).toList();
    }
    if (_viewingContinueListening) {
      return _filteredContinueEntries(ctrl, isAudio: true).map((e) => e.key).toList();
    }
    final isVideo = _tab == 0;
    final raw = isVideo ? ctrl.localVideos : ctrl.localAudios;
    if (_selectedPlaylistId == _kFavoritesPlaylistId) {
      return _filterAndSort(raw.where((m) => ctrl.favoriteMediaUris.contains(m.uri)).toList(), applyFolder: false)
          .map((e) => e.uri)
          .toList();
    }
    if (_selectedPlaylistId.isNotEmpty) {
      final pl = ctrl.playlistsFor(isVideo).cast<MediaPlaylist?>().firstWhere(
            (e) => e?.id == _selectedPlaylistId,
            orElse: () => null,
          );
      if (pl == null) return const [];
      final byUri = {for (final m in raw) m.uri: m};
      return [for (final u in pl.uris) if (byUri[u] != null) u];
    }
    return _filterAndSort(raw).map((e) => e.uri).toList();
  }

  List<_ContinueEntry> _filteredContinueEntries(BrowserController ctrl, {bool isAudio = false}) {
    final all = isAudio ? _buildContinueListening(ctrl) : _buildContinueWatching(ctrl);
    final filter = isAudio ? _clFilter : _cwFilter;
    final ql = _query.toLowerCase();
    return all.where((e) {
      if (filter == 1 && !e.isOnline) return false;
      if (filter == 2 && e.isOnline) return false;
      if (ql.isNotEmpty) {
        return e.title.toLowerCase().contains(ql) || e.sourceLabel.toLowerCase().contains(ql);
      }
      return true;
    }).toList();
  }

  bool _handleVaultPullNotification(ScrollNotification n) {
    if (n.depth != 0 || n.metrics.axis != Axis.vertical) return false;
    final canPullVault = (_tab == 0 || _tab == 1) && !_viewingVault && !_isDrilledIn && !_selecting && !_searchOpen;
    if (!canPullVault) {
      if (_vaultPullPx != 0.0 || _vaultPullArmed) {
        setState(() {
          _vaultPullPx = 0.0;
          _vaultPullArmed = false;
        });
      }
      return false;
    }
    if (n is ScrollUpdateNotification) {
      if (n.dragDetails != null) {
        // Active finger drag: track pull distance and arm at threshold.
        final over = -n.metrics.pixels;
        if (over > 8.0) {
          final armed = over >= _kVaultPullTriggerPx;
          if (armed && !_vaultPullArmed) AurexHaptics.pageSnap();
          if ((over - _vaultPullPx).abs() > 1.5 || armed != _vaultPullArmed) {
            setState(() {
              _vaultPullPx = over;
              _vaultPullArmed = armed;
            });
          }
        } else if (_vaultPullPx > 0.0 || _vaultPullArmed) {
          setState(() {
            _vaultPullPx = 0.0;
            _vaultPullArmed = false;
          });
        }
      } else {
        // Finger lifted (ballistic snap-back started): trigger immediately if armed!
        if (_vaultPullArmed) {
          unawaited(_openVault());
        } else if (_vaultPullPx > 0.0) {
          setState(() {
            _vaultPullPx = 0.0;
            _vaultPullArmed = false;
          });
        }
      }
    } else if (n is OverscrollNotification && n.dragDetails != null && n.overscroll < 0) {
      final nextOver = (_vaultPullPx + (-n.overscroll * 0.6)).clamp(0.0, _kVaultPullTriggerPx * 1.6);
      if (nextOver > 8.0) {
        final armed = nextOver >= _kVaultPullTriggerPx;
        if (armed && !_vaultPullArmed) AurexHaptics.pageSnap();
        if ((nextOver - _vaultPullPx).abs() > 1.5 || armed != _vaultPullArmed) {
          setState(() {
            _vaultPullPx = nextOver;
            _vaultPullArmed = armed;
          });
        }
      }
    } else if (n is ScrollEndNotification) {
      if (_vaultPullArmed) {
        unawaited(_openVault());
      } else if (_vaultPullPx > 0.0) {
        setState(() {
          _vaultPullPx = 0.0;
          _vaultPullArmed = false;
        });
      }
    }
    return false;
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final accent = _viewingVault
        ? _kVaultPurple
        : (_tab == 1 ? kMusicRed : ctrl.accentColor);

    final darkTheme = ThemeData(
      useMaterial3: true,
      brightness: Brightness.dark,
      colorSchemeSeed: accent,
      scaffoldBackgroundColor: const Color(0xFF070911),
    );

    return PopScope(
      canPop: !_isDrilledIn && !_selecting && !_searchOpen,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) _handleBack();
      },
      child: Theme(
        data: darkTheme,
        child: Builder(
          builder: (context) {
            final p = AurexPalette.of(context);
            return AnimatedBuilder(
              animation: ctrl,
              builder: (context, _) {

                final (headerTitle, headerSubtitle) = _headerTitleAndSubtitle(ctrl);

                return DaybreakBackdrop(
                  dark: true,
                  pureOled: ctrl.pureOled,
                  privateMode: _viewingVault,
                  musicGlow: _tab == 1 && !_viewingVault,
                  wallpaperId: ctrl.wallpaperId,
                  child: Scaffold(
                    backgroundColor: Colors.transparent,
                    resizeToAvoidBottomInset: false,
                    body: NotificationListener<ScrollNotification>(
                      onNotification: (n) {
                        if (n is ScrollStartNotification) {
                          DaybreakBackdrop.setScrolling(true);
                        } else if (n is ScrollEndNotification) {
                          DaybreakBackdrop.setScrolling(false);
                        }
                        return _handleVaultPullNotification(n);
                      },
                      child: lgw.GlassBackdropGroup(
                        child: Stack(
                          fit: StackFit.expand,
                          children: [
                                    AurexAnimatedSwitch(
                                      child: KeyedSubtree(
                                        key: ValueKey(
                                          'mh_${_viewingVault ? "vault" : _viewingContinueWatching ? "cw" : _viewingContinueListening ? "cl" : "${_tab}_${_selectedFolder}_${_selectedPlaylistId}"}',
                                        ),
                                        child: _viewingVault
                                            ? _buildVaultView(ctrl, p)
                                            : _viewingContinueWatching
                                                ? _buildContinueFullView(ctrl, p, accent, isAudio: false)
                                                : _viewingContinueListening
                                                    ? _buildContinueFullView(ctrl, p, kMusicRed, isAudio: true)
                                                    : (_tab == 0
                                                        ? _buildVideosBody(ctrl, p, accent)
                                                        : _buildAudioBody(ctrl, p, kMusicRed)),
                                      ),
                                    ),
                                    Positioned(
                                      top: 0,
                                      left: 0,
                                      right: 0,
                                      child: AurexGlassHeaderBar(
                                        padding: EdgeInsets.zero,
                                        child: _buildTopBar(ctrl, p, accent, headerTitle, headerSubtitle),
                                      ),
                                    ),
                                    if (_vaultPullPx > 24.0 && !_viewingVault)
                                      Positioned(
                                        top: MediaQuery.paddingOf(context).top + 86,
                                        left: 0,
                                        right: 0,
                                        child: Center(
                                          child: AnimatedScale(
                                            scale: _vaultPullArmed ? 1.04 : 0.96,
                                            duration: AurexMotion.fast,
                                            curve: AurexMotion.easeOutStrong,
                                            child: GlassSurface(
                                              radius: 99,
                                              variant: _vaultPullArmed ? GlassVariant.tinted : GlassVariant.liquid,
                                              tint: _vaultPullArmed ? _kVaultPurple : null,
                                              useBlur: true,
                                              padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
                                              child: Row(
                                                mainAxisSize: MainAxisSize.min,
                                                children: [
                                                  AppleIcon(
                                                    _vaultPullArmed ? AppleIcons.lockOpen : AppleIcons.lock,
                                                    size: 14,
                                                    color: _vaultPullArmed ? Colors.white : _kVaultPurple,
                                                  ),
                                                  const SizedBox(width: 7),
                                                  Text(
                                                    _vaultPullArmed
                                                        ? 'Release to unlock hidden videos'
                                                        : 'Keep pulling for hidden videos',
                                                    style: TextStyle(
                                                      color: _vaultPullArmed ? Colors.white : p.textPrimary,
                                                      fontSize: 12.5,
                                                      fontWeight: FontWeight.w600,
                                                    ),
                                                  ),
                                                ],
                                              ),
                                            ),
                                          ),
                                        ),
                                      ),
                                    // 3. Compact Interactive Bottom Toast Pill (clears dock + mini audio player)
                                    AnimatedPositioned(
                                      duration: AurexMotion.fast,
                                      curve: Curves.easeOutCubic,
                                      left: 16,
                                      right: 16,
                                      bottom: AurexToolbarSpec.bottomMarginFor(context) + 74 + (ctrl.audioState.active ? 68.0 : 0.0),
                                      child: ValueListenableBuilder<SnackMessage?>(
                                        valueListenable: ctrl.snackNotifier,
                                        builder: (ctx, snack, __) {
                                          final reduce = MediaQuery.disableAnimationsOf(ctx);
                                          final hasAction = snack?.actionLabel != null && snack?.onAction != null;
                                          final toastAccent = _viewingVault ? _kVaultPurple : (_tab == 1 ? kMusicRed : accent);
                                          return IgnorePointer(
                                            ignoring: snack == null,
                                            child: AnimatedSwitcher(
                                              duration: reduce ? Duration.zero : AurexMotion.fast,
                                              reverseDuration: reduce ? Duration.zero : const Duration(milliseconds: 140),
                                              switchInCurve: AurexMotion.easeApple,
                                              switchOutCurve: AurexMotion.easeExit,
                                              transitionBuilder: (c, anim) => SlideTransition(
                                                position: Tween<Offset>(begin: const Offset(0, 0.25), end: Offset.zero).animate(anim),
                                                child: FadeTransition(opacity: anim, child: c),
                                              ),
                                              child: snack == null
                                                  ? const SizedBox.shrink(key: ValueKey('mh_toast_none'))
                                                  : Center(
                                                      key: ValueKey('mh_snack_${snack.id}'),
                                                      child: AurexSwipeDismissToast(
                                                        onDismiss: ctrl.dismissToast,
                                                        child: AurexToastPill(
                                                          message: snack.text,
                                                          accent: toastAccent,
                                                          actionLabel: hasAction ? snack.actionLabel : null,
                                                          onAction: hasAction
                                                              ? () {
                                                                  AurexHaptics.tap();
                                                                  final fn = snack.onAction;
                                                                  ctrl.dismissToast();
                                                                  fn?.call();
                                                                }
                                                              : null,
                                                        ),
                                                      ),
                                                    ),
                                            ),
                                          );
                                        },
                                      ),
                                    ),
                                    // 4. Floating Bottom Dock (Selection Action Bar OR Mini Audio Player + Videos/Audio Dock + Search Circle)
                                    Positioned(
                                      left: AurexToolbarSpec.horizontalMarginFor(context),
                                      right: AurexToolbarSpec.horizontalMarginFor(context),
                                      bottom: AurexToolbarSpec.bottomMarginFor(context),
                                      child: _buildBottomArea(ctrl, p, accent),
                                    ),
                                  ],
                                ),
                              ),
                            ),
                          ),
                        );
              },
            );
          },
        ),
      ),
    );
  }

  Widget _buildTopBar(
    BrowserController ctrl,
    AurexPalette p,
    Color accent,
    String title,
    String subtitle,
  ) {
    if (_selecting) {
      final allKeys = _selectableKeysInCurrentView(ctrl);
      final allSel = allKeys.isNotEmpty && allKeys.every(_selectedKeys.contains);
      return UnifiedSelectionHeader(
        count: _selectedKeys.length,
        total: allKeys.length,
        allSelected: allSel,
        onCancel: _clearSelection,
        onToggleSelectAll: () {
          AurexHaptics.tick();
          setState(() {
            if (allSel) {
              _selectedKeys.clear();
            } else {
              _selectedKeys
                ..clear()
                ..addAll(allKeys);
            }
          });
        },
        accent: accent,
        t: ctrl.t,
      );
    }

    return Padding(
      padding: kAurexHeaderRowPadding,
      child: SizedBox(
        height: kAurexHeaderRowHeight,
        child: Row(
          children: [
            if (_isDrilledIn)
              GlassCircleButton(
                icon: AppleIcons.arrowBack,
                semanticLabel: 'Back',
                onTap: _handleBack,
                size: 40,
                iconSize: 19,
                useBlur: false,
              )
            else
              GlowPress(
                onTap: () {
                  AurexHaptics.tick();
                  if (widget.standalone) {
                    SystemNavigator.pop();
                  } else {
                    Navigator.pop(context);
                  }
                },
                radius: 22,
                swell: true,
                child: const AurexPlayerLogo(size: 44, shape: AurexLogoShape.circle),
              ),
            const SizedBox(width: 11),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                mainAxisAlignment: MainAxisAlignment.center,
                mainAxisSize: MainAxisSize.min,
                children: [
                  Text(
                    title,
                    style: TextStyle(
                      color: p.textPrimary,
                      fontSize: 22.5,
                      fontWeight: FontWeight.w700,
                      letterSpacing: -0.55,
                      height: 1.06,
                    ),
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                  if (subtitle.isNotEmpty) ...[
                    const SizedBox(height: 1.5),
                    Text(
                      subtitle,
                      style: TextStyle(
                        color: p.textSecondary,
                        fontSize: 12.0,
                        fontWeight: FontWeight.w500,
                        letterSpacing: -0.1,
                        height: 1.15,
                      ),
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ],
                ],
              ),
            ),
            const SizedBox(width: 8),
            // Right frosted glass capsule: [Sort ↑↓ | Settings ⚙]
            GlassSurface(
              radius: 22,
              variant: GlassVariant.bar,
              useBlur: false,
              padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 3),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  _CapsuleIconBtn(
                    icon: AppleIcons.swapVert,
                    label: 'Sort media',
                    onTap: () => _showSortSheet(accent),
                  ),
                  _CapsuleIconBtn(
                    icon: AppleIcons.settings,
                    label: 'Media settings',
                    onTap: _openMediaSettings,
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildBottomArea(BrowserController ctrl, AurexPalette p, Color accent) {
    return Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          if (!_selecting)
            Padding(
              padding: const EdgeInsets.only(bottom: 8),
              child: MiniAudioPlayerBar(ctrl: ctrl),
            ),
          if (_selecting)
            _buildSelectionActionBar(ctrl, p, accent)
          else if (_searchOpen)
            _buildSearchDock(p, accent)
          else if (!_viewingVault)
            Row(
              children: [
                Expanded(
                  child: AurexLiquidDockBar(
                    activeIndex: _tab,
                    itemCount: 2,
                    height: 52,
                    accent: _tab == 1 ? kMusicRed : ctrl.accentColor,
                    captureSignature: _tab,
                    onSelect: (idx) {
                      if (idx == _tab && !_isDrilledIn) return;
                      setState(() {
                        _tab = idx;
                        _selectedFolder = '';
                        _selectedPlaylistId = '';
                        _viewingContinueWatching = false;
                        _viewingContinueListening = false;
                        _viewingVault = false;
                        _selectedKeys.clear();
                      });
                    },
                    children: [
                      Row(
                        mainAxisAlignment: MainAxisAlignment.center,
                        children: [
                          AppleIcon(
                            AppleIcons.video,
                            size: 18,
                            color: _tab == 0 ? ctrl.accentColor : p.textSecondary,
                          ),
                          const SizedBox(width: 7),
                          Text(
                            'Videos',
                            style: TextStyle(
                              color: _tab == 0 ? ctrl.accentColor : p.textSecondary,
                              fontSize: 14,
                              fontWeight: _tab == 0 ? FontWeight.w700 : FontWeight.w500,
                              letterSpacing: -0.15,
                            ),
                          ),
                        ],
                      ),
                      Row(
                        mainAxisAlignment: MainAxisAlignment.center,
                        children: [
                          AppleIcon(
                            AppleIcons.musicNote,
                            size: 18,
                            color: _tab == 1 ? kMusicRed : p.textSecondary,
                          ),
                          const SizedBox(width: 7),
                          Text(
                            ctrl.t('Audio'),
                            style: TextStyle(
                              color: _tab == 1 ? kMusicRed : p.textSecondary,
                              fontSize: 14,
                              fontWeight: _tab == 1 ? FontWeight.w700 : FontWeight.w500,
                              letterSpacing: -0.15,
                            ),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
                const SizedBox(width: 10),
                GlassCircleButton(
                  icon: AppleIcons.search,
                  semanticLabel: 'Search media',
                  size: 52,
                  iconSize: 20,
                  useBlur: true,
                  onTap: _toggleSearch,
                ),
              ],
            ),
      ],
    );
  }

  Widget _buildSearchDock(AurexPalette p, Color accent) {
    final hint = _viewingVault
        ? 'Search private vault'
        : _viewingContinueWatching
            ? 'Search continue watching'
            : _viewingContinueListening
                ? 'Search continue listening'
                : (_tab == 0 ? 'Search videos or folders' : 'Search songs or folders');
    return GlassSurface(
      radius: 26,
      variant: GlassVariant.liquid,
      useBlur: true,
      padding: const EdgeInsets.symmetric(horizontal: 14),
      child: SizedBox(
        height: 52,
        child: Row(
          children: [
            AppleIcon(AppleIcons.search, size: 17, color: accent),
            const SizedBox(width: 10),
            Expanded(
              child: TextField(
                controller: _searchCtrl,
                focusNode: _searchFocus,
                style: TextStyle(color: p.textPrimary, fontSize: 15),
                decoration: InputDecoration(
                  hintText: hint,
                  hintStyle: TextStyle(color: p.textTertiary, fontSize: 15),
                  border: InputBorder.none,
                  isDense: true,
                ),
                onChanged: (v) => setState(() => _query = v.trim()),
              ),
            ),
            if (_query.isNotEmpty)
              GlassIconButton(
                icon: AppleIcons.close,
                semanticLabel: 'Clear query',
                size: 28,
                iconSize: 14,
                filled: false,
                tint: p.textTertiary,
                onTap: () {
                  _searchCtrl.clear();
                  setState(() => _query = '');
                },
              ),
            const SizedBox(width: 4),
            GlassPillButton(
              text: 'Done',
              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
              onTap: _toggleSearch,
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildPermissionBanner(BrowserController ctrl, AurexPalette p, Color accent) {
    if (ctrl.mediaPermGranted) return const SizedBox.shrink();
    return Padding(
      padding: const EdgeInsets.only(bottom: 12),
      child: GlassSurface(
        radius: kCardRadius,
        variant: GlassVariant.grouped,
        useBlur: false,
        padding: const EdgeInsets.all(12),
        child: Row(
          children: [
            SettingsSquircle(icon: AppleIcons.folderZip, color: accent, size: 34),
            const SizedBox(width: 10),
            Expanded(
              child: Text(
                'Allow media access to scan device videos & music (Downloads already shown).',
                style: TextStyle(color: p.textSecondary, fontSize: 12, height: 1.32),
              ),
            ),
            const SizedBox(width: 8),
            GlassPillButton(
              text: ctrl.t('Allow'),
              accent: true,
              accentColor: accent,
              padding: const EdgeInsets.symmetric(horizontal: 13, vertical: 8),
              onTap: ctrl.requestMediaPermissionsAndScan,
            ),
          ],
        ),
      ),
    );
  }

  // ── VIDEOS TAB ──────────────────────────────────────────────────────────────

  Widget _buildVideosBody(BrowserController ctrl, AurexPalette p, Color accent) {
    final raw = ctrl.localVideos;
    if (ctrl.mediaScanning && raw.isEmpty) {
      return Center(child: CircularProgressIndicator(color: accent));
    }

    if (_selectedFolder.isNotEmpty || _selectedPlaylistId.isNotEmpty) {
      return _buildDrilledLocalList(ctrl, p, accent, isVideo: true);
    }

    final cwEntries = _buildContinueWatching(ctrl);
    final folders = _buildFolders(raw);
    final allVideos = _filterAndSort(raw, applyFolder: false);
    final playlists = ctrl.playlistsFor(true);

    final topPad = MediaQuery.paddingOf(context).top + 84;
    final bottomPad = AurexToolbarSpec.bottomMarginFor(context) + 92;
    final orderedVidIds = _videoSection == 1 ? allVideos.map((v) => v.uri).toList(growable: false) : const <String>[];
    if (_videoSection == 1) _dragSelect.pruneMissing(orderedVidIds);

    return DragSelectRegion<String>(
      controller: _dragSelect,
      scrollController: _vidScrollCtrl,
      orderedIds: orderedVidIds,
      onStrokeEnd: () => setState(() {}),
      onApply: _applyDragSelect,
      child: AurexScrollEdgeWrapper(
      child: CustomScrollView(
        controller: _vidScrollCtrl,
        scrollCacheExtent: const ScrollCacheExtent.pixels(720),
        physics: _dragSelect.isDragging
            ? const NeverScrollableScrollPhysics()
            : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
        slivers: [
          SliverPadding(
            padding: EdgeInsets.fromLTRB(14, topPad, 14, 0),
            sliver: SliverToBoxAdapter(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  _buildPermissionBanner(ctrl, p, accent),

                  // 1. Continue watching horizontal carousel (merged Online + Local)
                  if (cwEntries.isNotEmpty && _query.isEmpty) ...[
                    AurexSectionHeader(
                      title: 'Continue watching',
                      actionLabel: 'Show all',
                      actionChevron: true,
                      accent: accent,
                      onAction: () {
                        AurexHaptics.tick();
                        setState(() => _viewingContinueWatching = true);
                      },
                    ),
                    const SizedBox(height: 10),
                    SizedBox(
                      height: 168,
                      child: ListView.separated(
                        clipBehavior: Clip.none,
                        scrollCacheExtent: const ScrollCacheExtent.pixels(640),
                        scrollDirection: Axis.horizontal,
                        physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                        itemCount: cwEntries.take(12).length,
                        separatorBuilder: (_, __) => const SizedBox(width: 10),
                        itemBuilder: (_, idx) => _buildContinueCard(ctrl, p, accent, cwEntries[idx]),
                      ),
                    ),
                    const SizedBox(height: 14),
                  ],

                  // 2. Full-width GlassSegmented switcher: Folders | All videos | Playlists
                  GlassSegmented(
                    options: const ['Folders', 'All videos', 'Playlists'],
                    selected: _videoSection,
                    accent: accent,
                    height: 42,
                    onSelect: (idx) => setState(() => _videoSection = idx),
                  ),
                  const SizedBox(height: 14),
                ],
              ),
            ),
          ),

          // 3. Active Section Body
          SliverPadding(
            padding: EdgeInsets.fromLTRB(14, 0, 14, bottomPad),
            sliver: _videoSection == 0
                ? _buildVideoFoldersSliver(folders, p)
                : SliverToBoxAdapter(
                    child: _videoSection == 1
                        ? _buildVideoRowsList(ctrl, p, accent, allVideos, activePl: null)
                        : _buildPlaylistsSection(ctrl, p, accent, isVideo: true, playlists: playlists),
                  ),
          ),
        ],
      ),
    ),
    );
  }

  Widget _buildContinueCard(
    BrowserController ctrl,
    AurexPalette p,
    Color accent,
    _ContinueEntry entry, {
    bool isAudio = false,
  }) {
    Future<void> resumeInPlayer() async {
      AurexHaptics.tick();
      if (isAudio) {
        if (entry.isOnline) {
          final openedNative = await ctrl.streamOnlineAudioInPlayer(
            entry.online!,
            standalone: widget.standalone,
          );
          if (!openedNative && !widget.standalone && mounted) {
            Navigator.pop(context);
          }
        } else {
          await ctrl.playLocalAudio(entry.local!, queueSource: ctrl.localAudios);
          if (mounted) {
            Navigator.push(context, AurexPageRoute.push(AudioPlayerScreen(ctrl: ctrl)));
          }
        }
      } else {
        if (entry.isOnline) {
          final openedNative = await ctrl.streamOnlineWatchInPlayer(
            entry.online!,
            standalone: widget.standalone,
          );
          if (!openedNative && !widget.standalone && mounted) {
            Navigator.pop(context);
          }
        } else {
          ctrl.playLocalMedia(entry.local!);
        }
      }
    }

    Future<void> openSourceOrResume() async {
      AurexHaptics.tick();
      if (entry.isOnline) {
        if (isAudio) {
          ctrl.resumeOnlineAudioInBrowser(entry.online!, standalone: widget.standalone);
        } else {
          ctrl.resumeOnlineWatchInBrowser(entry.online!, standalone: widget.standalone);
        }
        if (!widget.standalone && mounted) {
          Navigator.pop(context);
        }
      } else {
        await resumeInPlayer();
      }
    }

    return _SwipeUpDismissWrapper(
      key: ValueKey('${isAudio ? 'cl' : 'cw'}_card_${entry.key}'),
      onDismiss: () {
        if (isAudio) {
          if (entry.isOnline) {
            ctrl.removeOnlineAudio(entry.online!.pageUrl);
          } else {
            ctrl.removeLocalContinueListening(entry.local!.uri);
          }
        } else {
          if (entry.isOnline) {
            ctrl.removeOnlineWatch(entry.online!.pageUrl);
          } else {
            ctrl.removeLocalContinueWatching(entry.local!.uri);
          }
        }
      },
      child: SizedBox(
        width: 184,
        child: RepaintBoundary(
          child: GlassSurface(
            radius: 18,
            variant: GlassVariant.grouped,
            useBlur: false,
            child: ClipRRect(
              borderRadius: BorderRadius.circular(18),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  // 16:9 top thumbnail — tap directly resumes playback in Aurex Player
                  Listener(
                    behavior: HitTestBehavior.translucent,
                    onPointerDown: (_) {
                      if (entry.isOnline) {
                        if (isAudio) {
                          ctrl.prewarmOnlineAudioItem(entry.online!);
                        } else {
                          ctrl.prewarmOnlineWatchItem(entry.online!);
                        }
                      }
                    },
                    child: GlowPress(
                      radius: 0,
                      scaleOnPress: false,
                      onTap: () => unawaited(resumeInPlayer()),
                      onLongPress: () {
                        if (entry.isOnline) {
                          Clipboard.setData(ClipboardData(text: entry.online!.pageUrl));
                          AurexHaptics.success();
                          ctrl.notify('Link copied');
                        } else {
                          _showLocalItemActionsSheet(entry.local!, isVideo: !isAudio, activePl: null, accent: accent);
                        }
                      },
                      child: SizedBox(
                      width: 184,
                      height: 104,
                      child: Stack(
                        fit: StackFit.expand,
                        children: [
                          if (entry.isOnline)
                            _OnlineVideoThumb(
                              pageUrl: entry.online!.pageUrl,
                              title: entry.title,
                              thumbnailUrl: entry.online!.thumbnailUrl,
                            )
                          else
                            _LocalMediaThumbnail(uri: entry.local!.uri, isVideo: !isAudio, accent: accent),
                          const DecoratedBox(
                            decoration: BoxDecoration(
                              gradient: LinearGradient(
                                begin: Alignment.topCenter,
                                end: Alignment.bottomCenter,
                                colors: [Colors.transparent, Color(0x99000000)],
                                stops: [0.48, 1.0],
                              ),
                            ),
                          ),
                          // Centered translucent play circle
                          Center(
                            child: Container(
                              width: 34,
                              height: 34,
                              decoration: BoxDecoration(
                                shape: BoxShape.circle,
                                color: Colors.black.withAlpha(142),
                                border: Border.all(color: Colors.white.withAlpha(130), width: 1.0),
                              ),
                              alignment: Alignment.center,
                              child: Padding(
                                padding: const EdgeInsets.only(left: 2),
                                child: AppleIcon(AppleIcons.playArrow, size: 15, color: Colors.white),
                              ),
                            ),
                          ),
                          // Bottom-right dark duration pill
                          if (entry.durationLabel.isNotEmpty)
                            Positioned(
                              right: 7,
                              bottom: 8,
                              child: Container(
                                padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                                decoration: BoxDecoration(
                                  color: Colors.black.withAlpha(185),
                                  borderRadius: BorderRadius.circular(6),
                                ),
                                child: Text(
                                  entry.durationLabel,
                                  style: const TextStyle(
                                    color: Colors.white,
                                    fontSize: 10,
                                    fontWeight: FontWeight.w700,
                                    fontFeatures: [FontFeature.tabularFigures()],
                                  ),
                                ),
                              ),
                            ),
                          // Bottom 3dp accent progress bar
                          Positioned(
                            left: 0,
                            right: 0,
                            bottom: 0,
                            child: LinearProgressIndicator(
                              value: entry.progress.clamp(0.02, 1.0),
                              minHeight: 3,
                              color: accent,
                              backgroundColor: Colors.white.withAlpha(42),
                            ),
                          ),
                        ],
                      ),
                    ),
                    ),
                  ),
                  // Title/source footer — tap opens source website for online items, resumes local
                  Expanded(
                    child: GlowPress(
                      radius: 0,
                      scaleOnPress: false,
                      onTap: () => unawaited(openSourceOrResume()),
                      onLongPress: () {
                        if (entry.isOnline) {
                          Clipboard.setData(ClipboardData(text: entry.online!.pageUrl));
                          AurexHaptics.success();
                          ctrl.notify('Link copied');
                        } else {
                          _showLocalItemActionsSheet(entry.local!, isVideo: !isAudio, activePl: null, accent: accent);
                        }
                      },
                      child: Padding(
                        padding: const EdgeInsets.fromLTRB(10, 8, 10, 8),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          mainAxisAlignment: MainAxisAlignment.center,
                          children: [
                            Text(
                              entry.title,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(
                                color: p.textPrimary,
                                fontSize: 12.5,
                                fontWeight: FontWeight.w600,
                                letterSpacing: -0.1,
                              ),
                            ),
                            const SizedBox(height: 3.5),
                            Row(
                              children: [
                                if (entry.isOnline)
                                  FaviconAvatar(
                                    url: entry.online!.pageUrl,
                                    fallbackLetter: entry.title,
                                    fallbackColor: accent,
                                    size: 13,
                                  )
                                else
                                  AppleIcon(
                                    AppleIcons.folderZip,
                                    size: 11.5,
                                    color: p.textTertiary,
                                  ),
                                const SizedBox(width: 5),
                                Expanded(
                                  child: Text(
                                    entry.subtitleLabel,
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      color: p.textSecondary,
                                      fontSize: 10.8,
                                      fontWeight: FontWeight.w500,
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildVideoFoldersSliver(List<_FolderBucket> folders, AurexPalette p) {
    if (folders.isEmpty) {
      return const SliverToBoxAdapter(
        child: Padding(
          padding: EdgeInsets.symmetric(vertical: 40),
          child: AurexEmptyState(
            icon: AppleIcons.video,
            title: 'No video folders found',
            subtitle: 'Downloaded and device videos will group into folders here.',
          ),
        ),
      );
    }

    return SliverGrid.builder(
      itemCount: folders.length,
      gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
        crossAxisCount: 2,
        crossAxisSpacing: 11,
        mainAxisSpacing: 11,
        childAspectRatio: 0.94,
      ),
      itemBuilder: (_, idx) {
        final f = folders[idx];
        return RepaintBoundary(
          child: GlowPress(
            radius: 20,
            onTap: () {
              AurexHaptics.tick();
              setState(() => _selectedFolder = f.name);
            },
            child: GlassSurface(
              radius: 20,
              variant: GlassVariant.grouped,
              useBlur: false,
              child: ClipRRect(
                borderRadius: BorderRadius.circular(20),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    // 16:10 real HD thumbnail preview
                    Expanded(
                      child: Stack(
                        fit: StackFit.expand,
                        children: [
                          _LocalMediaThumbnail(uri: f.preview.uri, isVideo: true),
                          const DecoratedBox(
                            decoration: BoxDecoration(
                              gradient: LinearGradient(
                                begin: Alignment.topCenter,
                                end: Alignment.bottomCenter,
                                colors: [Colors.transparent, Color(0xA6000000)],
                                stops: [0.5, 1.0],
                              ),
                            ),
                          ),
                          // Bottom-left [▶ count] dark glass capsule badge
                          Positioned(
                            left: 8,
                            bottom: 8,
                            child: Container(
                              padding: const EdgeInsets.symmetric(horizontal: 7.5, vertical: 3.5),
                              decoration: BoxDecoration(
                                color: Colors.black.withAlpha(178),
                                borderRadius: BorderRadius.circular(9),
                                border: Border.all(color: Colors.white.withAlpha(38), width: 0.6),
                              ),
                              child: Row(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  AppleIcon(AppleIcons.video, size: 11.5, color: Colors.white),
                                  const SizedBox(width: 4.5),
                                  Text(
                                    '${f.items.length}',
                                    style: const TextStyle(
                                      color: Colors.white,
                                      fontSize: 11,
                                      fontWeight: FontWeight.w700,
                                      fontFeatures: [FontFeature.tabularFigures()],
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                    // Folder footer: name + count · total size
                    Padding(
                      padding: const EdgeInsets.fromLTRB(11, 9, 11, 10),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            f.name,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              color: p.textPrimary,
                              fontSize: 14.5,
                              fontWeight: FontWeight.w700,
                              letterSpacing: -0.2,
                            ),
                          ),
                          const SizedBox(height: 2),
                          Text(
                            '${f.items.length} ${f.items.length == 1 ? "video" : "videos"} · ${formatBytes(f.totalBytes)}',
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              color: p.textSecondary,
                              fontSize: 11.2,
                              fontWeight: FontWeight.w500,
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
        );
      },
    );
  }

  Widget _buildVideoRowsList(
    BrowserController ctrl,
    AurexPalette p,
    Color accent,
    List<LocalMediaItem> items, {
    required MediaPlaylist? activePl,
  }) {
    if (items.isEmpty) {
      return Padding(
        padding: EdgeInsets.symmetric(vertical: 40),
        child: AurexEmptyState(
          icon: AppleIcons.video,
          title: 'No videos found',
          subtitle: 'Try another search or rescan your media library.',
        ),
      );
    }

    return Column(
      children: [
        for (final m in items) _buildVideoRow(ctrl, p, accent, m, activePl: activePl),
      ],
    );
  }

  Widget _buildVideoRow(
    BrowserController ctrl,
    AurexPalette p,
    Color accent,
    LocalMediaItem m, {
    required MediaPlaylist? activePl,
  }) {
    final resume = ctrl.resumeForLocalMedia(m);
    final isSel = _selectedKeys.contains(m.uri);
    final resTag = MediaToolsEngine.playerText(m.resTag);

    return Padding(
      key: _dragSelect.keyFor(m.uri),
      padding: const EdgeInsets.only(bottom: 9),
      child: RepaintBoundary(
        child: SwipeActionRow(
          itemKey: ValueKey('mh_vid_${m.uri}'),
          enabled: !_selecting && !_dragSelect.isDragging,
          cornerRadius: 18,
          shareColor: accent,
          springBackOnDelete: false,
          onShare: () => ctrl.shareLocalMedia(m),
          onDelete: () => unawaited(_deleteLocalWithAccess([m])),
          child: AnimatedScale(
            scale: isSel ? 0.975 : 1.0,
            duration: AurexMotion.fast,
            curve: AurexMotion.easeSpring,
            child: GlassSurface(
              radius: 18,
              variant: GlassVariant.grouped,
              useBlur: false,
              borderAccent: isSel ? accent : null,
              padding: const EdgeInsets.fromLTRB(9, 8, 6, 8),
              onLongPress: () => _startDragSelect(m.uri),
              onTap: () {
                if (_selecting) {
                  _toggleSelectKey(m.uri);
                  return;
                }
                ctrl.playLocalMedia(m);
              },
              child: Row(
                children: [
                  if (_selecting) ...[
                    Padding(
                      padding: const EdgeInsets.only(right: 9, left: 2),
                      child: SelectDot(selected: isSel, accent: accent, size: 22),
                    ),
                  ],
                  // 106x64 16:10 real HD thumbnail
                  ClipRRect(
                    borderRadius: BorderRadius.circular(12),
                    child: SizedBox(
                      width: 106,
                      height: 64,
                      child: Stack(
                        fit: StackFit.expand,
                        children: [
                          _LocalMediaThumbnail(uri: m.uri, isVideo: true),
                          if (resTag.isNotEmpty)
                            Positioned(
                              left: 5,
                              top: 5,
                              child: Container(
                                padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 1.5),
                                decoration: BoxDecoration(
                                  color: accent.withAlpha(220),
                                  borderRadius: BorderRadius.circular(5),
                                ),
                                child: Text(
                                  resTag,
                                  style: const TextStyle(
                                    color: Colors.white,
                                    fontSize: 9,
                                    fontWeight: FontWeight.w800,
                                  ),
                                ),
                              ),
                            ),
                          if (m.durationMs > 0)
                            Positioned(
                              right: 5,
                              bottom: 5,
                              child: Container(
                                padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 1.5),
                                decoration: BoxDecoration(
                                  color: Colors.black.withAlpha(185),
                                  borderRadius: BorderRadius.circular(5),
                                ),
                                child: Text(
                                  formatDurationSec(m.durationMs / 1000.0),
                                  style: const TextStyle(
                                    color: Colors.white,
                                    fontSize: 9.5,
                                    fontWeight: FontWeight.w700,
                                    fontFeatures: [FontFeature.tabularFigures()],
                                  ),
                                ),
                              ),
                            ),
                          if (resume != null && resume.progress > 0.02)
                            Positioned(
                              left: 0,
                              right: 0,
                              bottom: 0,
                              child: LinearProgressIndicator(
                                value: resume.progress,
                                minHeight: 3,
                                color: accent,
                                backgroundColor: Colors.white.withAlpha(45),
                              ),
                            ),
                        ],
                      ),
                    ),
                  ),
                  const SizedBox(width: 11),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          m.title,
                          maxLines: 2,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            color: p.textPrimary,
                            fontSize: 14,
                            fontWeight: FontWeight.w600,
                            height: 1.22,
                            letterSpacing: -0.15,
                          ),
                        ),
                        const SizedBox(height: 4),
                        Text(
                          [
                            m.folder,
                            if (m.sizeBytes > 0) formatBytes(m.sizeBytes),
                          ].join(' · '),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                        ),
                      ],
                    ),
                  ),
                  if (!_selecting)
                    GlassIconButton(
                      icon: AppleIcons.moreVert,
                      semanticLabel: 'Video options',
                      size: 32,
                      iconSize: 16,
                      filled: false,
                      tint: p.textSecondary,
                      onTap: () => _showLocalItemActionsSheet(
                        m,
                        isVideo: true,
                        activePl: activePl,
                        accent: accent,
                      ),
                    ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }

  // ── AUDIO TAB ───────────────────────────────────────────────────────────────

  Widget _buildAudioBody(BrowserController ctrl, AurexPalette p, Color accent) {
    final raw = ctrl.localAudios;
    if (ctrl.mediaScanning && raw.isEmpty) {
      return Center(child: CircularProgressIndicator(color: accent));
    }

    if (_selectedFolder.isNotEmpty || _selectedPlaylistId.isNotEmpty) {
      return _buildDrilledLocalList(ctrl, p, accent, isVideo: false);
    }

    final folders = _buildFolders(raw);
    final allSongs = _filterAndSort(raw, applyFolder: false);
    final playlists = ctrl.playlistsFor(false);
    final clEntries = _buildContinueListening(ctrl);

    final orderedAudIds = _audioSection == 1 ? allSongs.map((a) => a.uri).toList(growable: false) : const <String>[];
    if (_audioSection == 1) _dragSelect.pruneMissing(orderedAudIds);

    return DragSelectRegion<String>(
      controller: _dragSelect,
      scrollController: _audScrollCtrl,
      orderedIds: orderedAudIds,
      onStrokeEnd: () => setState(() {}),
      onApply: _applyDragSelect,
      child: AurexScrollEdgeWrapper(
      child: ListView(
        controller: _audScrollCtrl,
        cacheExtent: 720,
        physics: _dragSelect.isDragging
            ? const NeverScrollableScrollPhysics()
            : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
        padding: EdgeInsets.fromLTRB(14, MediaQuery.paddingOf(context).top + 84, 14, AurexToolbarSpec.bottomMarginFor(context) + 92),
        children: [
          _buildPermissionBanner(ctrl, p, accent),

          // 1. Continue listening horizontal carousel (merged Online + Local)
          if (clEntries.isNotEmpty && _query.isEmpty) ...[
            AurexSectionHeader(
              title: 'Continue listening',
              actionLabel: 'Show all',
              actionChevron: true,
              accent: accent,
              onAction: () {
                AurexHaptics.tick();
                setState(() => _viewingContinueListening = true);
              },
            ),
            const SizedBox(height: 10),
            SizedBox(
              height: 168,
              child: ListView.separated(
                clipBehavior: Clip.none,
                scrollCacheExtent: const ScrollCacheExtent.pixels(640),
                scrollDirection: Axis.horizontal,
                physics: const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                itemCount: clEntries.take(12).length,
                separatorBuilder: (_, __) => const SizedBox(width: 10),
                itemBuilder: (_, idx) => _buildContinueCard(
                  ctrl,
                  p,
                  accent,
                  clEntries[idx],
                  isAudio: true,
                ),
              ),
            ),
            const SizedBox(height: 18),
          ],

          GlassSegmented(
            options: const ['Folders', 'Songs', 'Playlists'],
            selected: _audioSection,
            accent: accent,
            height: 42,
            onSelect: (idx) => setState(() => _audioSection = idx),
          ),
          const SizedBox(height: 14),

          if (_audioSection == 0)
            _buildAudioFoldersList(folders, p, accent)
          else if (_audioSection == 1)
            _buildAudioSongsSection(ctrl, p, accent, allSongs, activePl: null)
          else
            _buildPlaylistsSection(ctrl, p, accent, isVideo: false, playlists: playlists),
        ],
      ),
    ),
    );
  }

  Widget _buildAudioFoldersList(List<_FolderBucket> folders, AurexPalette p, Color accent) {
    if (folders.isEmpty) {
      return Padding(
        padding: EdgeInsets.symmetric(vertical: 40),
        child: AurexEmptyState(
          icon: AppleIcons.musicNote,
          title: 'No audio folders found',
          subtitle: 'Music and downloaded audio files will appear here.',
        ),
      );
    }

    return Column(
      children: [
        for (final f in folders)
          Padding(
            padding: const EdgeInsets.only(bottom: 8),
            child: GlowPress(
              radius: 18,
              onTap: () {
                AurexHaptics.tick();
                setState(() => _selectedFolder = f.name);
              },
              child: GlassSurface(
                radius: 18,
                variant: GlassVariant.grouped,
                useBlur: false,
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                child: Row(
                  children: [
                    Container(
                      width: 44,
                      height: 44,
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(13),
                        color: accent.withAlpha(36),
                        border: Border.all(color: accent.withAlpha(88), width: 0.8),
                      ),
                      alignment: Alignment.center,
                      child: AppleIcon(AppleIcons.folderZip, size: 20, color: accent),
                    ),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            f.name,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w600),
                          ),
                          const SizedBox(height: 2),
                          Text(
                            '${f.items.length} ${f.items.length == 1 ? "song" : "songs"} · ${formatBytes(f.totalBytes)}',
                            style: TextStyle(color: p.textSecondary, fontSize: 12),
                          ),
                        ],
                      ),
                    ),
                    AppleIcon(AppleIcons.chevronRight, size: 15, color: p.textTertiary),
                  ],
                ),
              ),
            ),
          ),
      ],
    );
  }

  Widget _buildAudioSongsSection(
    BrowserController ctrl,
    AurexPalette p,
    Color accent,
    List<LocalMediaItem> items, {
    required MediaPlaylist? activePl,
  }) {
    if (items.isEmpty) {
      return Padding(
        padding: EdgeInsets.symmetric(vertical: 40),
        child: AurexEmptyState(
          icon: AppleIcons.musicNote,
          title: 'No audio tracks found',
          subtitle: 'Downloads and device music will appear here.',
        ),
      );
    }

    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.only(bottom: 11),
          child: Row(
            children: [
              Expanded(
                child: GlassPillButton(
                  text: 'Play all',
                  icon: AppleIcons.playArrow,
                  accent: true,
                  accentColor: accent,
                  padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
                  onTap: () async {
                    final tracks = items
                        .map((a) => AudioTrackItem(
                              uri: a.uri,
                              title: a.title,
                              artist: a.artist.isNotEmpty ? a.artist : a.folder,
                            ))
                        .toList();
                    await ctrl.playAudioQueue(tracks, startIndex: 0, shuffle: false);
                    if (mounted) {
                      Navigator.push(context, AurexPageRoute.push(AudioPlayerScreen(ctrl: ctrl)));
                    }
                  },
                ),
              ),
              const SizedBox(width: 9),
              Expanded(
                child: GlassPillButton(
                  text: ctrl.t('Shuffle'),
                  icon: AppleIcons.shuffle,
                  padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
                  onTap: () async {
                    final tracks = items
                        .map((a) => AudioTrackItem(
                              uri: a.uri,
                              title: a.title,
                              artist: a.artist.isNotEmpty ? a.artist : a.folder,
                            ))
                        .toList();
                    await ctrl.playAudioQueue(tracks, startIndex: 0, shuffle: true);
                    if (mounted) {
                      Navigator.push(context, AurexPageRoute.push(AudioPlayerScreen(ctrl: ctrl)));
                    }
                  },
                ),
              ),
            ],
          ),
        ),
        for (final a in items) _buildAudioRow(ctrl, p, accent, a, items, activePl: activePl),
      ],
    );
  }

  Widget _buildAudioRow(
    BrowserController ctrl,
    AurexPalette p,
    Color accent,
    LocalMediaItem a,
    List<LocalMediaItem> queueSource, {
    required MediaPlaylist? activePl,
  }) {
    final fav = ctrl.favoriteMediaUris.contains(a.uri);
    final isSel = _selectedKeys.contains(a.uri);

    return Padding(
      key: _dragSelect.keyFor(a.uri),
      padding: const EdgeInsets.only(bottom: 8),
      child: RepaintBoundary(
        child: SwipeActionRow(
          itemKey: ValueKey('mh_aud_${a.uri}'),
          enabled: !_selecting && !_dragSelect.isDragging,
          cornerRadius: 18,
          shareColor: accent,
          springBackOnDelete: false,
          onShare: () => ctrl.shareLocalMedia(a),
          onDelete: () => unawaited(_deleteLocalWithAccess([a])),
          child: AnimatedScale(
            scale: isSel ? 0.975 : 1.0,
            duration: AurexMotion.fast,
            curve: AurexMotion.easeSpring,
            child: GlassSurface(
              radius: 18,
              variant: GlassVariant.grouped,
              useBlur: false,
              borderAccent: isSel ? accent : null,
              padding: const EdgeInsets.fromLTRB(10, 8, 6, 8),
              onLongPress: () => _startDragSelect(a.uri),
              onTap: () async {
                if (_selecting) {
                  _toggleSelectKey(a.uri);
                  return;
                }
                await ctrl.playLocalAudio(a, queueSource: queueSource);
                if (mounted) {
                  Navigator.push(context, AurexPageRoute.push(AudioPlayerScreen(ctrl: ctrl)));
                }
              },
              child: Row(
                children: [
                  if (_selecting) ...[
                    Padding(
                      padding: const EdgeInsets.only(right: 9),
                      child: SelectDot(selected: isSel, accent: accent, size: 22),
                    ),
                  ],
                  ClipRRect(
                    borderRadius: BorderRadius.circular(12),
                    child: SizedBox(
                      width: 48,
                      height: 48,
                      child: _LocalMediaThumbnail(uri: a.uri, isVideo: false, accent: accent),
                    ),
                  ),
                  const SizedBox(width: 11),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Text(
                          a.title,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(
                            color: p.textPrimary,
                            fontSize: 14.5,
                            fontWeight: FontWeight.w600,
                            letterSpacing: -0.1,
                          ),
                        ),
                        const SizedBox(height: 2.5),
                        Text(
                          [
                            if (a.artist.isNotEmpty) a.artist else a.folder,
                            if (a.durationMs > 0) formatDurationSec(a.durationMs / 1000.0),
                            if (a.sizeBytes > 0) formatBytes(a.sizeBytes),
                          ].join(' · '),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(color: p.textSecondary, fontSize: 11.8),
                        ),
                      ],
                    ),
                  ),
                  if (!_selecting) ...[
                    GlassIconButton(
                      icon: fav ? AppleIcons.favorite : AppleIcons.favoriteBorder,
                      semanticLabel: 'Favorite',
                      size: 30,
                      iconSize: 15,
                      filled: false,
                      tint: fav ? kMusicRed : p.textTertiary,
                      onTap: () => ctrl.toggleFavoriteMedia(a.uri),
                    ),
                    GlassIconButton(
                      icon: AppleIcons.moreVert,
                      semanticLabel: 'Audio options',
                      size: 30,
                      iconSize: 16,
                      filled: false,
                      tint: p.textSecondary,
                      onTap: () => _showLocalItemActionsSheet(
                        a,
                        isVideo: false,
                        activePl: activePl,
                        accent: accent,
                      ),
                    ),
                  ],
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }

  // ── PLAYLISTS SECTION (Videos & Audio) ──────────────────────────────────────

  Widget _buildPlaylistsSection(
    BrowserController ctrl,
    AurexPalette p,
    Color accent, {
    required bool isVideo,
    required List<MediaPlaylist> playlists,
  }) {
    final raw = isVideo ? ctrl.localVideos : ctrl.localAudios;
    final favItems = raw.where((m) => ctrl.favoriteMediaUris.contains(m.uri)).toList();

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        GlowPress(
          radius: 18,
          onTap: () {
            AurexHaptics.tick();
            setState(() => _selectedPlaylistId = _kFavoritesPlaylistId);
          },
          child: GlassSurface(
            radius: 18,
            variant: GlassVariant.grouped,
            useBlur: false,
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 11),
            child: Row(
              children: [
                SettingsSquircle(icon: AppleIcons.star, color: kMusicRed, size: 44),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        'Favorites',
                        style: TextStyle(color: p.textPrimary, fontSize: 15.5, fontWeight: FontWeight.w700),
                      ),
                      const SizedBox(height: 1.5),
                      Text(
                        '${favItems.length} ${isVideo ? (favItems.length == 1 ? "video" : "videos") : (favItems.length == 1 ? "song" : "songs")}',
                        style: TextStyle(color: p.textSecondary, fontSize: 12),
                      ),
                    ],
                  ),
                ),
                if (favItems.isNotEmpty)
                  GlassCircleButton(
                    icon: AppleIcons.playArrow,
                    semanticLabel: 'Play favorites',
                    size: 36,
                    iconSize: 16,
                    accentFill: kMusicRed,
                    onTap: () async {
                      if (isVideo) {
                        ctrl.playLocalMedia(favItems.first);
                      } else {
                        final tracks = favItems
                            .map((a) => AudioTrackItem(
                                  uri: a.uri,
                                  title: a.title,
                                  artist: a.artist.isNotEmpty ? a.artist : a.folder,
                                ))
                            .toList();
                        await ctrl.playAudioQueue(tracks, startIndex: 0);
                        if (mounted) {
                          Navigator.push(context, AurexPageRoute.push(AudioPlayerScreen(ctrl: ctrl)));
                        }
                      }
                    },
                  )
                else
                  AppleIcon(AppleIcons.chevronRight, size: 15, color: p.textTertiary),
              ],
            ),
          ),
        ),
        const SizedBox(height: 16),

        AurexSectionHeader(
          title: 'Your playlists',
          compact: true,
          accent: accent,
          actionLabel: '+ New',
          actionChevron: false,
          onAction: () => _showCreatePlaylistDialog(isVideo),
        ),
        const SizedBox(height: 8),

        if (playlists.isEmpty)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 28),
            child: AurexEmptyState(
              icon: AppleIcons.queueMusic,
              title: 'No custom playlists yet',
              subtitle: 'Tap + New to create a playlist for your ${isVideo ? "videos" : "songs"}.',
            ),
          )
        else
          for (final pl in playlists)
            Padding(
              padding: const EdgeInsets.only(bottom: 8),
              child: GlowPress(
                radius: 18,
                onTap: () {
                  AurexHaptics.tick();
                  setState(() => _selectedPlaylistId = pl.id);
                },
                onLongPress: () => _showManagePlaylistDialog(pl),
                child: GlassSurface(
                  radius: 18,
                  variant: GlassVariant.grouped,
                  useBlur: false,
                  padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                  child: Row(
                    children: [
                      SettingsSquircle(icon: AppleIcons.queueMusic, color: accent, size: 42),
                      const SizedBox(width: 12),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              pl.name,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w600),
                            ),
                            const SizedBox(height: 1.5),
                            Text(
                              '${pl.uris.length} ${pl.uris.length == 1 ? "item" : "items"}',
                              style: TextStyle(color: p.textSecondary, fontSize: 12),
                            ),
                          ],
                        ),
                      ),
                      GlassIconButton(
                        icon: AppleIcons.edit,
                        semanticLabel: 'Edit playlist',
                        size: 30,
                        iconSize: 14,
                        filled: false,
                        tint: p.textSecondary,
                        onTap: () => _showManagePlaylistDialog(pl),
                      ),
                      AppleIcon(AppleIcons.chevronRight, size: 15, color: p.textTertiary),
                    ],
                  ),
                ),
              ),
            ),
      ],
    );
  }

  // ── DRILLED FOLDER / PLAYLIST LIST ──────────────────────────────────────────

  Widget _buildDrilledLocalList(
    BrowserController ctrl,
    AurexPalette p,
    Color accent, {
    required bool isVideo,
  }) {
    final raw = isVideo ? ctrl.localVideos : ctrl.localAudios;
    MediaPlaylist? activePl;
    List<LocalMediaItem> items;

    if (_selectedPlaylistId == _kFavoritesPlaylistId) {
      items = _filterAndSort(
        raw.where((m) => ctrl.favoriteMediaUris.contains(m.uri)).toList(),
        applyFolder: false,
      );
    } else if (_selectedPlaylistId.isNotEmpty) {
      activePl = ctrl.playlistsFor(isVideo).cast<MediaPlaylist?>().firstWhere(
            (e) => e?.id == _selectedPlaylistId,
            orElse: () => null,
          );
      if (activePl != null) {
        final byUri = {for (final m in raw) m.uri: m};
        final plItems = [for (final u in activePl.uris) if (byUri[u] != null) byUri[u]!];
        items = _query.isEmpty ? plItems : _filterAndSort(plItems, applyFolder: false);
      } else {
        items = const [];
      }
    } else {
      items = _filterAndSort(raw, applyFolder: true);
    }

    final orderedDrillIds = items.map((e) => e.uri).toList(growable: false);
    _dragSelect.pruneMissing(orderedDrillIds);

    return DragSelectRegion<String>(
      controller: _dragSelect,
      scrollController: _drillScrollCtrl,
      orderedIds: orderedDrillIds,
      onStrokeEnd: () => setState(() {}),
      onApply: _applyDragSelect,
      child: AurexScrollEdgeWrapper(
      child: ListView(
        controller: _drillScrollCtrl,
        cacheExtent: 720,
        physics: _dragSelect.isDragging
            ? const NeverScrollableScrollPhysics()
            : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
        padding: EdgeInsets.fromLTRB(14, MediaQuery.paddingOf(context).top + 84, 14, AurexToolbarSpec.bottomMarginFor(context) + 92),
        children: [
          if (isVideo)
            _buildVideoRowsList(ctrl, p, accent, items, activePl: activePl)
          else
            _buildAudioSongsSection(ctrl, p, accent, items, activePl: activePl),
        ],
      ),
    ),
    );
  }

  // ── FULL CONTINUE WATCHING VIEW ("Show all >") ──────────────────────────────

  Widget _buildContinueFullView(
    BrowserController ctrl,
    AurexPalette p,
    Color accent, {
    required bool isAudio,
  }) {
    final entries = _filteredContinueEntries(ctrl, isAudio: isAudio);
    final orderedIds = entries.map((e) => e.key).toList(growable: false);
    _dragSelect.pruneMissing(orderedIds);
    final scrollCtrl = isAudio ? _clScrollCtrl : _cwScrollCtrl;
    final filter = isAudio ? _clFilter : _cwFilter;

    return DragSelectRegion<String>(
      controller: _dragSelect,
      scrollController: scrollCtrl,
      orderedIds: orderedIds,
      onStrokeEnd: () => setState(() {}),
      onApply: _applyDragSelect,
      child: AurexScrollEdgeWrapper(
      child: ListView(
        controller: scrollCtrl,
        cacheExtent: 720,
        physics: _dragSelect.isDragging
            ? const NeverScrollableScrollPhysics()
            : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
        padding: EdgeInsets.fromLTRB(14, MediaQuery.paddingOf(context).top + 84, 14, AurexToolbarSpec.bottomMarginFor(context) + 92),
        children: [
          GlassSegmented(
            options: const ['All', 'Online', 'Local'],
            selected: filter,
            accent: accent,
            height: 40,
            onSelect: (idx) => setState(() {
              if (isAudio) {
                _clFilter = idx;
              } else {
                _cwFilter = idx;
              }
            }),
          ),
          const SizedBox(height: 12),

          if (!ctrl.saveOnlineVideoHistory && filter != 2)
            Padding(
              padding: const EdgeInsets.only(bottom: 10),
              child: GlassSurface(
                radius: kCardRadius,
                variant: GlassVariant.grouped,
                useBlur: false,
                padding: const EdgeInsets.all(11),
                child: Row(
                  children: [
                    SettingsSquircle(icon: AppleIcons.history, color: const Color(0xFFFF9F0A), size: 30),
                    const SizedBox(width: 10),
                    Expanded(
                      child: Text(
                        isAudio ? 'Online listening history is paused.' : 'Online watch history is paused.',
                        style: TextStyle(color: p.textSecondary, fontSize: 12.5),
                      ),
                    ),
                    GlassPillButton(
                      text: 'Resume',
                      accent: true,
                      accentColor: accent,
                      padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6),
                      onTap: () => ctrl.setSaveOnlineVideoHistory(true),
                    ),
                  ],
                ),
              ),
            ),

          if (entries.isEmpty)
            Padding(
              padding: EdgeInsets.symmetric(vertical: 42),
              child: AurexEmptyState(
                icon: isAudio ? AppleIcons.headphones : AppleIcons.playCircle,
                title: 'Nothing to resume yet',
                subtitle: isAudio
                    ? 'Listen to any local or web audio to save your place automatically.'
                    : 'Watch any local or web video to save your place automatically.',
              ),
            )
          else ...[
            AurexSectionHeader(
              title: 'History (${entries.length})',
              compact: true,
              accent: p.badText,
              actionLabel: ctrl.t('Clear all'),
              actionChevron: false,
              onAction: () async {
                final ok = await showGlassConfirmDialog(
                  context,
                  title: isAudio ? 'Clear continue listening?' : 'Clear continue watching?',
                  message:
                      'Removes saved resume progress for ${filter == 1 ? "online" : filter == 2 ? "local" : "all"} ${isAudio ? "audio" : "videos"}.',
                  confirmLabel: ctrl.t('Clear'),
                  cancelLabel: ctrl.t('Cancel'),
                  destructive: true,
                );
                if (!ok) return;
                if (isAudio) {
                  if (filter != 2) ctrl.clearOnlineAudioHistory();
                  if (filter != 1) await ctrl.clearAllLocalContinueListening();
                } else {
                  if (filter != 2) ctrl.clearOnlineWatchHistory();
                  if (filter != 1) await ctrl.clearAllLocalContinueWatching();
                }
              },
            ),
            const SizedBox(height: 8),
            for (final entry in entries)
              _buildContinueHistoryRow(ctrl, p, accent, entry, isAudio: isAudio),
          ],
        ],
      ),
    ),
    );
  }

  Widget _buildContinueHistoryRow(
    BrowserController ctrl,
    AurexPalette p,
    Color accent,
    _ContinueEntry entry, {
    required bool isAudio,
  }) {
    final isSel = _selectedKeys.contains(entry.key);

    Future<void> resumeInPlayer() async {
      AurexHaptics.tick();
      if (isAudio) {
        if (entry.isOnline) {
          final openedNative = await ctrl.streamOnlineAudioInPlayer(
            entry.online!,
            standalone: widget.standalone,
          );
          if (!openedNative && !widget.standalone && mounted) {
            Navigator.pop(context);
          }
        } else {
          await ctrl.playLocalAudio(entry.local!, queueSource: ctrl.localAudios);
          if (mounted) {
            Navigator.push(context, AurexPageRoute.push(AudioPlayerScreen(ctrl: ctrl)));
          }
        }
      } else {
        if (entry.isOnline) {
          final openedNative = await ctrl.streamOnlineWatchInPlayer(
            entry.online!,
            standalone: widget.standalone,
          );
          if (!openedNative && !widget.standalone && mounted) {
            Navigator.pop(context);
          }
        } else {
          ctrl.playLocalMedia(entry.local!);
        }
      }
    }

    Future<void> openSourceOrResume() async {
      AurexHaptics.tick();
      if (entry.isOnline) {
        if (isAudio) {
          ctrl.resumeOnlineAudioInBrowser(entry.online!, standalone: widget.standalone);
        } else {
          ctrl.resumeOnlineWatchInBrowser(entry.online!, standalone: widget.standalone);
        }
        if (!widget.standalone && mounted) {
          Navigator.pop(context);
        }
      } else {
        await resumeInPlayer();
      }
    }

    return Padding(
      key: _dragSelect.keyFor(entry.key),
      padding: const EdgeInsets.only(bottom: 9),
      child: RepaintBoundary(
        child: SwipeActionRow(
          itemKey: ValueKey('${isAudio ? 'cl' : 'cw'}_row_${entry.key}'),
          enabled: !_selecting && !_dragSelect.isDragging,
          cornerRadius: 18,
          shareColor: accent,
          canShare: true,
          onShare: () {
            if (entry.isOnline) {
              ctrl.shareOnlineWatchLinks([entry.online!]);
            } else {
              ctrl.shareLocalMedia(entry.local!);
            }
          },
          onDelete: () {
            if (isAudio) {
              if (entry.isOnline) {
                ctrl.removeOnlineAudio(entry.online!.pageUrl);
              } else {
                ctrl.removeLocalContinueListening(entry.local!.uri);
              }
            } else {
              if (entry.isOnline) {
                ctrl.removeOnlineWatch(entry.online!.pageUrl);
              } else {
                ctrl.removeLocalContinueWatching(entry.local!.uri);
              }
            }
          },
          child: AnimatedScale(
            scale: isSel ? 0.975 : 1.0,
            duration: AurexMotion.fast,
            curve: AurexMotion.easeSpring,
            child: GlassSurface(
            radius: 18,
            variant: GlassVariant.grouped,
            useBlur: false,
            borderAccent: isSel ? accent : null,
            padding: const EdgeInsets.fromLTRB(9, 8, 6, 8),
            onLongPress: () => _startDragSelect(entry.key),
            onTap: () {
              if (_selecting) {
                _toggleSelectKey(entry.key);
                return;
              }
              unawaited(openSourceOrResume());
            },
            child: Row(
              children: [
                if (_selecting) ...[
                  Padding(
                    padding: const EdgeInsets.only(right: 9, left: 2),
                    child: SelectDot(selected: isSel, accent: accent, size: 22),
                  ),
                ],
                GestureDetector(
                  behavior: HitTestBehavior.opaque,
                  onTapDown: (_) {
                    if (!_selecting && entry.isOnline) {
                      if (isAudio) {
                        ctrl.prewarmOnlineAudioItem(entry.online!);
                      } else {
                        ctrl.prewarmOnlineWatchItem(entry.online!);
                      }
                    }
                  },
                  onTap: () {
                    if (_selecting) {
                      _toggleSelectKey(entry.key);
                      return;
                    }
                    unawaited(resumeInPlayer());
                  },
                  child: ClipRRect(
                    borderRadius: BorderRadius.circular(12),
                    child: SizedBox(
                      width: 110,
                      height: 68,
                      child: Stack(
                        fit: StackFit.expand,
                        children: [
                          if (entry.isOnline)
                            _OnlineVideoThumb(
                              pageUrl: entry.online!.pageUrl,
                              title: entry.title,
                              thumbnailUrl: entry.online!.thumbnailUrl,
                            )
                          else
                            _LocalMediaThumbnail(uri: entry.local!.uri, isVideo: !isAudio, accent: accent),
                        Positioned(
                          left: 5,
                          top: 5,
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 1.5),
                            decoration: BoxDecoration(
                              color: (entry.isOnline ? accent : Colors.black).withAlpha(210),
                              borderRadius: BorderRadius.circular(5),
                            ),
                            child: Text(
                              entry.badgeLabel,
                              style: const TextStyle(
                                color: Colors.white,
                                fontSize: 8.8,
                                fontWeight: FontWeight.w800,
                              ),
                            ),
                          ),
                        ),
                        if (entry.durationLabel.isNotEmpty)
                          Positioned(
                            right: 5,
                            bottom: 5,
                            child: Container(
                              padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 1.5),
                              decoration: BoxDecoration(
                                color: Colors.black.withAlpha(185),
                                borderRadius: BorderRadius.circular(5),
                              ),
                              child: Text(
                                entry.durationLabel,
                                style: const TextStyle(
                                  color: Colors.white,
                                  fontSize: 9.5,
                                  fontWeight: FontWeight.w700,
                                  fontFeatures: [FontFeature.tabularFigures()],
                                ),
                              ),
                            ),
                          ),
                        Positioned(
                          left: 0,
                          right: 0,
                          bottom: 0,
                          child: LinearProgressIndicator(
                            value: entry.progress.clamp(0.02, 1.0),
                            minHeight: 3,
                            color: accent,
                            backgroundColor: Colors.white.withAlpha(45),
                          ),
                        ),
                        ],
                      ),
                    ),
                  ),
                ),
                const SizedBox(width: 11),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        entry.title,
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          color: p.textPrimary,
                          fontSize: 14,
                          fontWeight: FontWeight.w600,
                          height: 1.2,
                        ),
                      ),
                      const SizedBox(height: 4),
                      Row(
                        children: [
                          if (entry.isOnline)
                            FaviconAvatar(
                              url: entry.online!.pageUrl,
                              fallbackLetter: entry.title,
                              fallbackColor: accent,
                              size: 13,
                            )
                          else
                            AppleIcon(
                              AppleIcons.folderZip,
                              size: 11.5,
                              color: p.textTertiary,
                            ),
                          const SizedBox(width: 5),
                          Expanded(
                            child: Text(
                              entry.subtitleLabel,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                            ),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
                if (!_selecting) ...[
                  if (entry.isOnline)
                    GlassIconButton(
                      icon: AppleIcons.copy,
                      semanticLabel: 'Copy link',
                      size: 30,
                      iconSize: 14,
                      filled: false,
                      tint: p.textSecondary,
                      onTap: () {
                        Clipboard.setData(ClipboardData(text: entry.online!.pageUrl));
                        AurexHaptics.success();
                        ctrl.notify('Link copied');
                      },
                    ),
                  GlassIconButton(
                    icon: AppleIcons.close,
                    semanticLabel: isAudio ? 'Remove from continue listening' : 'Remove from continue watching',
                    size: 30,
                    iconSize: 14,
                    filled: false,
                    tint: p.textTertiary,
                    onTap: () {
                      if (isAudio) {
                        if (entry.isOnline) {
                          ctrl.removeOnlineAudio(entry.online!.pageUrl);
                        } else {
                          ctrl.removeLocalContinueListening(entry.local!.uri);
                        }
                      } else {
                        if (entry.isOnline) {
                          ctrl.removeOnlineWatch(entry.online!.pageUrl);
                        } else {
                          ctrl.removeLocalContinueWatching(entry.local!.uri);
                        }
                      }
                    },
                  ),
                ],
              ],
            ),
          ),
          ),
        ),
      ),
    );
  }

  // ── PRIVATE VIDEO VAULT VIEW ────────────────────────────────────────────────

  Widget _buildVaultView(BrowserController ctrl, AurexPalette p) {
    if (!ctrl.vaultUnlocked) {
      return Padding(
        padding: const EdgeInsets.fromLTRB(22, 12, 22, 22),
        child: Column(
          children: [
            const Spacer(),
            GlassSurface(
              radius: 46,
              variant: GlassVariant.bar,
              useBlur: true,
              child: SizedBox(
                width: 92,
                height: 92,
                child: Center(child: AppleIcon(AppleIcons.lock, color: _kVaultPurple, size: 34)),
              ),
            ),
            const SizedBox(height: 16),
            Text(
              'Private Video Vault',
              style: TextStyle(color: p.textPrimary, fontSize: 20, fontWeight: FontWeight.w700, letterSpacing: -0.4),
            ),
            const SizedBox(height: 6),
            Text(
              'Hidden videos & audio stay invisible to Gallery & File Managers.',
              style: TextStyle(color: p.textSecondary, fontSize: 13),
              textAlign: TextAlign.center,
            ),
            const Spacer(),
            GlassPrimaryButton(
              text: 'Unlock Vault',
              accentColor: _kVaultPurple,
              onTap: ctrl.unlockVideoVault,
            ),
          ],
        ),
      );
    }

    final sortedVault = VideoVaultEngine.filterAndSort(
      ctrl.vaultItems,
      query: _query,
      sortMode: ctrl.mediaSortMode,
      ascending: ctrl.mediaSortAsc,
    );

    final orderedVaultIds = sortedVault.map((e) => e.id).toList(growable: false);
    _dragSelect.pruneMissing(orderedVaultIds);

    return DragSelectRegion<String>(
      controller: _dragSelect,
      scrollController: _vaultScrollCtrl,
      orderedIds: orderedVaultIds,
      onStrokeEnd: () => setState(() {}),
      onApply: _applyDragSelect,
      child: AurexScrollEdgeWrapper(
      child: ListView(
        controller: _vaultScrollCtrl,
        cacheExtent: 640,
        physics: _dragSelect.isDragging
            ? const NeverScrollableScrollPhysics()
            : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
        padding: EdgeInsets.fromLTRB(14, MediaQuery.paddingOf(context).top + 84, 14, AurexToolbarSpec.bottomMarginFor(context) + 92),
        children: [
          AurexSectionHeader(
            title: 'Hidden media (${ctrl.vaultItems.length}) · ${formatBytes(VideoVaultEngine.totalSizeBytes(ctrl.vaultItems))}',
            compact: true,
            accent: _kVaultPurple,
            actionLabel: 'Lock now',
            actionChevron: false,
            onAction: () {
              ctrl.lockVideoVault();
              setState(() => _viewingVault = false);
            },
          ),
          const SizedBox(height: 12),
          if (sortedVault.isEmpty)
            Padding(
              padding: EdgeInsets.symmetric(vertical: 34),
              child: AurexEmptyState(
                icon: AppleIcons.lock,
                title: 'Vault is empty',
                subtitle: 'Tap ••• on any video or audio item and choose "Hide in Private Vault".',
              ),
            )
          else
            for (final item in sortedVault)
              Padding(
                key: _dragSelect.keyFor(item.id),
                padding: const EdgeInsets.only(bottom: 9),
                child: RepaintBoundary(
                  child: SwipeActionRow(
                    itemKey: ValueKey('mh_vault_${item.id}'),
                    enabled: !_selecting && !_dragSelect.isDragging,
                    cornerRadius: 18,
                    shareColor: _kVaultPurple,
                    springBackOnDelete: false,
                    onShare: () => ctrl.shareVaultItem(item),
                    onDelete: () => unawaited(ctrl.deleteVaultItem(item)),
                    child: AnimatedScale(
                      scale: _selectedKeys.contains(item.id) ? 0.975 : 1.0,
                      duration: AurexMotion.fast,
                      curve: AurexMotion.easeSpring,
                      child: GlassSurface(
                        radius: 18,
                        variant: GlassVariant.grouped,
                        useBlur: false,
                        borderAccent: _selectedKeys.contains(item.id) ? _kVaultPurple : null,
                        padding: const EdgeInsets.fromLTRB(9, 8, 6, 8),
                        onLongPress: () => _startDragSelect(item.id),
                        onTap: () {
                          if (_selecting) {
                            _toggleSelectKey(item.id);
                            return;
                          }
                          ctrl.playVaultItem(item, queueItems: sortedVault);
                        },
                        child: Row(
                          children: [
                            if (_selecting) ...[
                              Padding(
                                padding: const EdgeInsets.only(right: 9, left: 2),
                                child: SelectDot(
                                  selected: _selectedKeys.contains(item.id),
                                  accent: _kVaultPurple,
                                  size: 22,
                                ),
                              ),
                            ],
                            // Unified 106x64 16:10 video thumbnail (or 48x48 audio) matching main media rows
                            ClipRRect(
                              borderRadius: BorderRadius.circular(12),
                              child: SizedBox(
                                width: item.isVideo ? 106 : 48,
                                height: item.isVideo ? 64 : 48,
                                child: Stack(
                                  fit: StackFit.expand,
                                  children: [
                                    _LocalMediaThumbnail(
                                      uri: item.vaultPath,
                                      isVideo: item.isVideo,
                                      accent: _kVaultPurple,
                                    ),
                                    if (item.isVideo && item.durationMs > 0)
                                      Positioned(
                                        right: 5,
                                        bottom: 5,
                                        child: Container(
                                          padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 1.5),
                                          decoration: BoxDecoration(
                                            color: Colors.black.withAlpha(185),
                                            borderRadius: BorderRadius.circular(5),
                                          ),
                                          child: Text(
                                            formatDurationSec(item.durationMs / 1000.0),
                                            style: const TextStyle(
                                              color: Colors.white,
                                              fontSize: 9.5,
                                              fontWeight: FontWeight.w700,
                                              fontFeatures: [FontFeature.tabularFigures()],
                                            ),
                                          ),
                                        ),
                                      ),
                                  ],
                                ),
                              ),
                            ),
                            const SizedBox(width: 11),
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(
                                    item.title,
                                    maxLines: 2,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(
                                      color: p.textPrimary,
                                      fontSize: 14,
                                      fontWeight: FontWeight.w600,
                                      height: 1.22,
                                      letterSpacing: -0.15,
                                    ),
                                  ),
                                  const SizedBox(height: 4),
                                  Text(
                                    [
                                      if (!item.isVideo && item.durationMs > 0)
                                        formatDurationSec(item.durationMs / 1000.0),
                                      if (item.sizeBytes > 0) formatBytes(item.sizeBytes),
                                      'Private Vault',
                                    ].join(' · '),
                                    maxLines: 1,
                                    overflow: TextOverflow.ellipsis,
                                    style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                                  ),
                                ],
                              ),
                            ),
                            if (!_selecting)
                              GlassIconButton(
                                icon: AppleIcons.moreVert,
                                semanticLabel: 'Vault item options',
                                size: 32,
                                iconSize: 16,
                                filled: false,
                                tint: p.textSecondary,
                                onTap: () => _showVaultItemActionsSheet(item),
                              ),
                          ],
                        ),
                      ),
                    ),
                  ),
                ),
              ),
        ],
      ),
    ),
    );
  }

  // ── MULTI-SELECT ACTION BAR ─────────────────────────────────────────────────

  Widget _buildSelectionActionBar(BrowserController ctrl, AurexPalette p, Color accent) {
    if (_viewingVault) {
      return UnifiedSelectionActionBar(
        children: [
          UnifiedSelectionAction(
            icon: AppleIcons.lockOpen,
            label: 'Restore',
            tint: _kVaultPurple,
            onTap: () async {
              final picked = ctrl.vaultItems.where((v) => _selectedKeys.contains(v.id)).toList();
              _clearSelection();
              await ctrl.exportVaultBatch(picked);
            },
          ),
          UnifiedSelectionAction(
            icon: AppleIcons.delete,
            label: ctrl.t('Delete'),
            tint: p.badText,
            onTap: () async {
              final picked = ctrl.vaultItems.where((v) => _selectedKeys.contains(v.id)).toList();
              if (picked.isEmpty) return;
              _clearSelection();
              await ctrl.deleteVaultBatch(picked);
            },
          ),
        ],
      );
    }

    if (_viewingContinueWatching || _viewingContinueListening) {
      final isAudio = _viewingContinueListening;
      return UnifiedSelectionActionBar(
        children: [
          UnifiedSelectionAction(
            icon: AppleIcons.share,
            label: 'Share',
            tint: accent,
            onTap: () async {
              final all = isAudio ? _buildContinueListening(ctrl) : _buildContinueWatching(ctrl);
              final onlinePicked = all
                  .where((e) => e.isOnline && _selectedKeys.contains(e.key))
                  .map((e) => e.online!)
                  .toList();
              _clearSelection();
              if (onlinePicked.isNotEmpty) {
                await ctrl.shareOnlineWatchLinks(onlinePicked);
              }
            },
          ),
          UnifiedSelectionAction(
            icon: AppleIcons.delete,
            label: 'Remove',
            tint: p.badText,
            onTap: () {
              final all = isAudio ? _buildContinueListening(ctrl) : _buildContinueWatching(ctrl);
              final onlineKeys = <String>{};
              for (final e in all) {
                if (!_selectedKeys.contains(e.key)) continue;
                if (e.isOnline) {
                  onlineKeys.add(e.online!.pageUrl);
                } else if (isAudio) {
                  ctrl.removeLocalContinueListening(e.local!.uri);
                } else {
                  ctrl.removeLocalContinueWatching(e.local!.uri);
                }
              }
              if (onlineKeys.isNotEmpty) {
                if (isAudio) {
                  ctrl.removeOnlineAudioBatch(onlineKeys);
                } else {
                  ctrl.removeOnlineWatchBatch(onlineKeys);
                }
              }
              _clearSelection();
            },
          ),
        ],
      );
    }

    final isVideo = _tab == 0;
    final src = isVideo ? ctrl.localVideos : ctrl.localAudios;
    return UnifiedSelectionActionBar(
      children: [
        UnifiedSelectionAction(
          icon: AppleIcons.queueMusic,
          label: 'Playlist',
          tint: accent,
          onTap: () {
            final picked = src.where((m) => _selectedKeys.contains(m.uri)).toList();
            if (picked.isNotEmpty) _showAddBatchToPlaylistSheet(picked, isVideo);
          },
        ),
        UnifiedSelectionAction(
          icon: AppleIcons.lock,
          label: 'Vault',
          tint: _kVaultPurple,
          onTap: () async {
            final picked = src.where((m) => _selectedKeys.contains(m.uri)).toList();
            _clearSelection();
            await ctrl.hideLocalMediaBatchToVault(picked);
          },
        ),
        UnifiedSelectionAction(
          icon: AppleIcons.delete,
          label: ctrl.t('Delete'),
          tint: p.badText,
          onTap: () async {
            final picked = src.where((m) => _selectedKeys.contains(m.uri)).toList();
            if (picked.isEmpty) return;
            _clearSelection();
            await _deleteLocalWithAccess(picked);
          },
        ),
      ],
    );
  }
}

// ── SUPPORTING MODELS & WIDGETS ──────────────────────────────────────────────

class _FolderBucket {
  final String name;
  final List<LocalMediaItem> items;
  final int totalBytes;
  final int newestSec;
  final LocalMediaItem preview;

  const _FolderBucket({
    required this.name,
    required this.items,
    required this.totalBytes,
    required this.newestSec,
    required this.preview,
  });
}

class _ContinueEntry {
  final OnlineWatchItem? online;
  final LocalMediaItem? local;
  final LocalResumeEntry? localResume;

  const _ContinueEntry.online(this.online)
      : local = null,
        localResume = null;

  const _ContinueEntry.local(this.local, this.localResume) : online = null;

  bool get isOnline => online != null;

  String get key => isOnline ? 'on:${online!.pageUrl}' : 'loc:${local!.uri}';

  int get sortAtMs => isOnline ? online!.updatedAtMs : (localResume?.ts ?? 0);

  String get title => isOnline ? online!.title : local!.title;

  double get progress => isOnline ? online!.progress : (localResume?.progress ?? 0.0);

  String get sourceLabel {
    if (isOnline) {
      final host = hostOfUrl(online!.pageUrl).toLowerCase();
      if (host.contains('youtube.com') || host.contains('youtu.be')) return 'YouTube';
      return host.isEmpty ? 'Web' : host;
    }
    return local!.folder;
  }

  String get badgeLabel {
    if (isOnline) return 'WEB';
    final res = MediaToolsEngine.playerText(local!.resTag);
    return res.isNotEmpty ? res : 'LOCAL';
  }

  String get durationLabel {
    final durSec = isOnline
        ? online!.durationSec
        : ((localResume?.durMs ?? local!.durationMs) / 1000.0);
    if (durSec <= 0) return '';
    return formatDurationSec(durSec);
  }

  String get subtitleLabel {
    final posSec = isOnline ? online!.positionSec : ((localResume?.posMs ?? 0) / 1000.0);
    final durSec = isOnline
        ? online!.durationSec
        : ((localResume?.durMs ?? local!.durationMs) / 1000.0);
    final leftSec = (durSec - posSec).clamp(0.0, double.infinity);
    if (durSec > 1 && leftSec >= 2) {
      return '$sourceLabel · ${formatDurationSec(leftSec)} left';
    }
    return sourceLabel;
  }
}



class _CapsuleIconBtn extends StatelessWidget {
  final AppleIconData icon;
  final String label;
  final VoidCallback onTap;

  const _CapsuleIconBtn({
    required this.icon,
    required this.label,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Semantics(
      button: true,
      label: label,
      child: GlowPress(
        onTap: onTap,
        radius: 18,
        child: SizedBox(
          width: 36,
          height: 36,
          child: Center(child: AppleIcon(icon, size: 17.5, color: p.textPrimary)),
        ),
      ),
    );
  }
}

/// Real native HD thumbnail loader backed by `AurexMediaHub.getMediaThumbPath` + RAM/disk cache.
class _LocalMediaThumbnail extends StatefulWidget {
  final String uri;
  final bool isVideo;
  final Color? accent;

  const _LocalMediaThumbnail({
    required this.uri,
    required this.isVideo,
    this.accent,
  });

  @override
  State<_LocalMediaThumbnail> createState() => _LocalMediaThumbnailState();
}

class _LocalMediaThumbnailState extends State<_LocalMediaThumbnail> {
  String? _path;
  bool _loaded = false;

  @override
  void initState() {
    super.initState();
    _resolve();
  }

  @override
  void didUpdateWidget(covariant _LocalMediaThumbnail oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.uri != widget.uri || oldWidget.isVideo != widget.isVideo) {
      _resolve();
    }
  }

  void _resolve() {
    final cached = NativeBridge.getCachedMediaThumbSync(widget.uri, isVideo: widget.isVideo);
    if (cached != null) {
      _path = cached;
      _loaded = true;
      return;
    }
    _path = null;
    _loaded = false;
    final reqUri = widget.uri;
    final reqVid = widget.isVideo;
    NativeBridge.getMediaThumb(reqUri, isVideo: reqVid).then((p) {
      if (!mounted || widget.uri != reqUri || widget.isVideo != reqVid) return;
      setState(() {
        _path = p;
        _loaded = true;
      });
    });
  }

  @override
  Widget build(BuildContext context) {
    final path = _path;
    return Stack(
      fit: StackFit.expand,
      children: [
        _fallback(),
        if (path != null && path.isNotEmpty)
          Image.file(
            File(path),
            fit: BoxFit.cover,
            cacheWidth: widget.isVideo ? 420 : 192,
            gaplessPlayback: true,
            frameBuilder: (_, child, frame, wasSync) {
              if (wasSync) return child;
              return AnimatedOpacity(
                opacity: frame == null ? 0.0 : 1.0,
                duration: const Duration(milliseconds: 180),
                curve: Curves.easeOutCubic,
                child: child,
              );
            },
            errorBuilder: (_, __, ___) => const SizedBox.shrink(),
          ),
      ],
    );
  }

  Widget _fallback() {
    final acc = widget.accent ?? (widget.isVideo ? const Color(0xFF0A84FF) : kMusicRed);
    return DecoratedBox(
      decoration: BoxDecoration(
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [
            const Color(0xFF141A2E),
            Color.lerp(const Color(0xFF0A0D18), acc, _loaded ? 0.22 : 0.14)!,
          ],
        ),
      ),
      child: Center(
        child: AppleIcon(
          widget.isVideo ? AppleIcons.video : AppleIcons.musicNote,
          size: widget.isVideo ? 22 : 19,
          color: Colors.white.withAlpha(115),
        ),
      ),
    );
  }
}

/// Online video thumbnail backed by AurexImageCache (RAM LRU + 7-day disk cache)
/// for instant Frame-0 rendering and smooth crossfade with zero pop-in jump.
class _OnlineVideoThumb extends StatefulWidget {
  final String pageUrl;
  final String title;
  final String thumbnailUrl;

  const _OnlineVideoThumb({
    required this.pageUrl,
    required this.title,
    this.thumbnailUrl = '',
  });

  @override
  State<_OnlineVideoThumb> createState() => _OnlineVideoThumbState();
}

class _OnlineVideoThumbState extends State<_OnlineVideoThumb> {
  Uint8List? _bytes;
  String _resolvedUrl = '';
  bool _syncHit = false;
  int _gen = 0;

  String _computeThumbUrl() {
    final t = widget.thumbnailUrl.trim();
    if (t.startsWith('http://') || t.startsWith('https://')) return t;
    final ytId = MediaToolsEngine.ytThumbIdOf(widget.pageUrl);
    if (ytId != null && ytId.isNotEmpty) {
      final candidates = MediaToolsEngine.ytThumbCandidates(ytId);
      if (candidates.isNotEmpty) return candidates.last;
    }
    return '';
  }

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void didUpdateWidget(covariant _OnlineVideoThumb oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.pageUrl != widget.pageUrl || oldWidget.thumbnailUrl != widget.thumbnailUrl) {
      _load();
    }
  }

  void _load() {
    final url = _computeThumbUrl();
    _resolvedUrl = url;
    final g = ++_gen;
    if (url.isEmpty) {
      _bytes = null;
      _syncHit = false;
      return;
    }
    final ram = AurexImageCache.instance.peekRam(url);
    if (ram != null && ram.isNotEmpty) {
      _bytes = ram;
      _syncHit = true;
      return;
    }
    _bytes = null;
    _syncHit = false;
    AurexImageCache.instance.fetch(url, referer: widget.pageUrl).then((data) {
      if (!mounted || g != _gen || data == null || data.isEmpty) return;
      setState(() {
        _bytes = data;
      });
    });
  }

  Widget _fallback(String host, bool isYt) => DecoratedBox(
        decoration: BoxDecoration(
          gradient: LinearGradient(
            begin: Alignment.topLeft,
            end: Alignment.bottomRight,
            colors: isYt
                ? const [Color(0xFF2B1222), Color(0xFF111528)]
                : const [Color(0xFF1A2240), Color(0xFF0E1326)],
          ),
        ),
        child: Center(
          child: SiteBadge(host: host, size: 38, letter: widget.title),
        ),
      );

  @override
  Widget build(BuildContext context) {
    final host = hostOfUrl(widget.pageUrl);
    final isYt = host.toLowerCase().contains('youtube') || host.toLowerCase().contains('youtu.be');
    final data = _bytes;
    return Stack(
      fit: StackFit.expand,
      children: [
        _fallback(host, isYt),
        if (data != null && data.isNotEmpty)
          Image.memory(
            data,
            key: ValueKey<String>(_resolvedUrl),
            fit: BoxFit.cover,
            cacheWidth: 480,
            gaplessPlayback: true,
            filterQuality: FilterQuality.medium,
            frameBuilder: (_, child, frame, wasSync) {
              if (wasSync || _syncHit) return child;
              return AnimatedOpacity(
                opacity: frame == null ? 0.0 : 1.0,
                duration: const Duration(milliseconds: 180),
                curve: Curves.easeOutCubic,
                child: child,
              );
            },
            errorBuilder: (_, __, ___) => const SizedBox.shrink(),
          ),
      ],
    );
  }
}

/// Swipe-up-to-dismiss card wrapper for Continue Watching carousel cards.
class _SwipeUpDismissWrapper extends StatefulWidget {
  final Widget child;
  final VoidCallback onDismiss;
  final double cornerRadius = 18.0;

  const _SwipeUpDismissWrapper({
    super.key,
    required this.child,
    required this.onDismiss,
  });

  @override
  State<_SwipeUpDismissWrapper> createState() => _SwipeUpDismissWrapperState();
}

class _SwipeUpDismissWrapperState extends State<_SwipeUpDismissWrapper>
    with TickerProviderStateMixin {
  static const double _kThreshold = 58.0;
  static const Color _kDeleteRed = Color(0xFFFF453A);

  final ValueNotifier<double> _dy = ValueNotifier<double>(0.0);
  final ValueNotifier<double> _popScale = ValueNotifier<double>(1.0);
  AnimationController? _slideCtrl;
  AnimationController? _popCtrl;
  bool _armed = false;
  bool _dismissing = false;

  void _ensureControllers() {
    _slideCtrl ??= AnimationController.unbounded(vsync: this)
      ..addListener(() => _dy.value = _slideCtrl!.value);
    _popCtrl ??= AnimationController(vsync: this, duration: const Duration(milliseconds: 200))
      ..addListener(() {
        final t = _popCtrl!.value;
        final s = t < 0.45
            ? 1.0 + 0.24 * (t / 0.45)
            : 1.24 - 0.24 * ((t - 0.45) / 0.55);
        _popScale.value = s;
      });
  }

  void _springBack() {
    _ensureControllers();
    _slideCtrl!.value = _dy.value;
    _slideCtrl!.animateTo(
      0.0,
      duration: const Duration(milliseconds: 220),
      curve: Curves.easeOutCubic,
    );
  }

  void _commitDismiss() {
    if (_dismissing) return;
    _dismissing = true;
    _armed = false;
    AurexHaptics.destructive();
    _ensureControllers();
    _slideCtrl!.value = _dy.value;
    _slideCtrl!
        .animateTo(
          -170.0,
          duration: const Duration(milliseconds: 170),
          curve: AurexMotion.easeOutStrong,
        )
        .whenComplete(() {
      if (!mounted) return;
      _dismissing = false;
      widget.onDismiss();
      if (mounted) {
        _popScale.value = 1.0;
        _dy.value = 0.0;
      }
    });
  }

  @override
  void dispose() {
    _slideCtrl?.dispose();
    _popCtrl?.dispose();
    _dy.dispose();
    _popScale.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      behavior: HitTestBehavior.opaque,
      onVerticalDragStart: (_) {
        if (_dismissing) return;
        _slideCtrl?.stop();
        _armed = false;
        AurexHaptics.dragStart();
      },
      onVerticalDragUpdate: (d) {
        if (_dismissing) return;
        final cur = _dy.value;
        if (d.delta.dy < 0 || cur < 0) {
          final raw = cur + d.delta.dy;
          final next = raw >= -86.0
              ? raw.clamp(-86.0, 0.0)
              : (-86.0 + (raw + 86.0) * 0.28).clamp(-124.0, 0.0);
          final armed = next <= -_kThreshold;
          if (armed && !_armed) {
            AurexHaptics.pageSnap();
            _ensureControllers();
            _popCtrl!.forward(from: 0.0);
          } else if (!armed && _armed) {
            AurexHaptics.tick();
          }
          _armed = armed;
          _dy.value = next;
        }
      },
      onVerticalDragEnd: (d) {
        if (_dismissing) return;
        final v = d.velocity.pixelsPerSecond.dy;
        if (_armed || (_dy.value < -24.0 && v < -480)) {
          _commitDismiss();
        } else {
          _armed = false;
          _springBack();
        }
      },
      onVerticalDragCancel: () {
        if (_dismissing) return;
        _armed = false;
        _springBack();
      },
      child: ValueListenableBuilder<double>(
        valueListenable: _dy,
        child: widget.child,
        builder: (_, dy, cachedChild) {
          if (dy.abs() < 0.5) return cachedChild!;
          final pull = -dy;
          final reveal = ((pull - 12.0) / 42.0).clamp(0.0, 1.0);
          final pillH = (pull + 20.0).clamp(0.0, 180.0);
          final contentAlpha = (1.0 - 0.52 * (pull / 145.0).clamp(0.0, 1.0)).clamp(0.28, 1.0);
          return ClipRRect(
            borderRadius: BorderRadius.circular(widget.cornerRadius),
            child: Stack(
              children: [
                Positioned(
                  left: 0,
                  right: 0,
                  bottom: 0,
                  height: pillH,
                  child: DecoratedBox(
                    decoration: BoxDecoration(
                      color: _kDeleteRed,
                      borderRadius: BorderRadius.circular(widget.cornerRadius),
                    ),
                    child: Align(
                      alignment: Alignment.bottomCenter,
                      child: Padding(
                        padding: const EdgeInsets.only(bottom: 14),
                        child: ValueListenableBuilder<double>(
                          valueListenable: _popScale,
                          builder: (_, pop, __) {
                            final scale = (0.65 + 0.35 * reveal) * pop;
                            return Opacity(
                              opacity: reveal,
                              child: Transform.scale(
                                scale: scale,
                                child: const AppleIcon(AppleIcons.delete, color: Colors.white, size: 23),
                              ),
                            );
                          },
                        ),
                      ),
                    ),
                  ),
                ),
                Transform.translate(
                  offset: Offset(0, dy),
                  child: contentAlpha >= 0.999
                      ? cachedChild!
                      : Opacity(opacity: contentAlpha, child: cachedChild!),
                ),
              ],
            ),
          );
        },
      ),
    );
  }
}
