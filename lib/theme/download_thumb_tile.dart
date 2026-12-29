import 'dart:async';
import 'dart:io';
import 'package:flutter/material.dart';
import '../core/browser_models.dart';
import '../core/engines/media_tools_engine.dart';
import '../core/native_bridge.dart';
import 'apple_icons.dart';
import 'aurex_theme.dart';
import 'file_type_tile.dart';

/// Displays a crisp rounded video/media thumbnail for a [DownloadItem] while
/// downloading or completed, with instant [FileTypeTile] underlay (never blank),
/// smooth fade-in when decoded, optional play badge for completed media, and
/// local video frame extraction fallback.
class DownloadThumbTile extends StatefulWidget {
  final DownloadItem item;
  final double width;
  final double height;
  final double radius;
  final bool showQualityBadge;
  final bool showProgressBar;
  final bool showPlayOverlay;
  final Color? accentColor;

  const DownloadThumbTile({
    super.key,
    required this.item,
    this.width = 58,
    this.height = 38,
    this.radius = 10,
    this.showQualityBadge = true,
    this.showProgressBar = true,
    this.showPlayOverlay = false,
    this.accentColor,
  });

  static final Map<String, String?> _localThumbCache = <String, String?>{};

  static String resolveUrl(DownloadItem item) {
    final direct = item.thumbnailUrl.trim();
    if (direct.startsWith('http://') || direct.startsWith('https://')) {
      return direct;
    }
    final ytId = MediaToolsEngine.ytThumbIdOf(item.sourcePageUrl) ??
        MediaToolsEngine.ytThumbIdOf(item.referer) ??
        MediaToolsEngine.ytThumbIdOf(item.url);
    if (ytId != null) {
      final cands = MediaToolsEngine.ytThumbCandidates(ytId);
      if (cands.isNotEmpty) return cands.last;
    }
    return '';
  }

  @override
  State<DownloadThumbTile> createState() => _DownloadThumbTileState();
}

class _DownloadThumbTileState extends State<DownloadThumbTile> {
  String? _localPath;
  bool _netFailed = false;
  bool _localLoaded = false;

  bool get _isVideo {
    final m = widget.item.mime.toLowerCase();
    if (m.startsWith('video/')) return true;
    final n = widget.item.fileName.toLowerCase();
    return n.endsWith('.mp4') ||
        n.endsWith('.webm') ||
        n.endsWith('.mkv') ||
        n.endsWith('.mov') ||
        n.endsWith('.ts') ||
        n.endsWith('.m4v') ||
        n.endsWith('.3gp') ||
        n.endsWith('.avi') ||
        n.endsWith('.flv');
  }

  bool get _isAudio {
    if (widget.item.isAudioOnly) return true;
    final m = widget.item.mime.toLowerCase();
    if (m.startsWith('audio/')) return true;
    final n = widget.item.fileName.toLowerCase();
    return n.endsWith('.mp3') ||
        n.endsWith('.m4a') ||
        n.endsWith('.aac') ||
        n.endsWith('.opus') ||
        n.endsWith('.ogg') ||
        n.endsWith('.flac') ||
        n.endsWith('.wav');
  }

  bool get _isImage {
    final m = widget.item.mime.toLowerCase();
    if (m.startsWith('image/')) return true;
    final n = widget.item.fileName.toLowerCase();
    return n.endsWith('.jpg') ||
        n.endsWith('.jpeg') ||
        n.endsWith('.png') ||
        n.endsWith('.webp');
  }

  @override
  void initState() {
    super.initState();
    _maybeLoadLocalThumb();
  }

  @override
  void didUpdateWidget(covariant DownloadThumbTile oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.item.id != widget.item.id ||
        oldWidget.item.thumbnailUrl != widget.item.thumbnailUrl ||
        oldWidget.item.status != widget.item.status) {
      _netFailed = false;
      _localLoaded = false;
      _localPath = null;
      _maybeLoadLocalThumb();
    }
  }

  void _maybeLoadLocalThumb() {
    if (_localLoaded) return;
    final netUrl = DownloadThumbTile.resolveUrl(widget.item);
    if (netUrl.isNotEmpty && !_netFailed) return;
    if (widget.item.status != DlStatus.done || (!_isVideo && !_isImage)) return;
    final target = widget.item.publicUri.isNotEmpty
        ? widget.item.publicUri
        : widget.item.filePath;
    if (target.isEmpty) return;
    _localLoaded = true;
    if (DownloadThumbTile._localThumbCache.containsKey(target)) {
      _localPath = DownloadThumbTile._localThumbCache[target];
      return;
    }
    unawaited(NativeBridge.getMediaThumb(target, isVideo: _isVideo).then((path) {
      if (DownloadThumbTile._localThumbCache.length > 60) {
        DownloadThumbTile._localThumbCache.remove(
          DownloadThumbTile._localThumbCache.keys.first,
        );
      }
      DownloadThumbTile._localThumbCache[target] = path;
      if (mounted && path != null && path.isNotEmpty) {
        setState(() => _localPath = path);
      }
    }));
  }

  Widget _fallbackTile() {
    final d = widget.item;
    final kindLabel = d.isAudioOnly || d.mime.toLowerCase().startsWith('audio/')
        ? 'AUDIO'
        : (d.isHls
            ? 'HLS'
            : (d.isDash
                ? 'DASH'
                : ((_isVideo || d.qualityLabel.isNotEmpty) ? 'VIDEO' : '')));
    return FileTypeTile(
      name: d.fileName,
      kindLabel: kindLabel,
      size: widget.height,
    );
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = widget.accentColor ?? Theme.of(context).colorScheme.primary;
    final netUrl = DownloadThumbTile.resolveUrl(widget.item);
    final hasNet = netUrl.isNotEmpty && !_netFailed;
    final hasLocal = _localPath != null && _localPath!.isNotEmpty;

    if (!hasNet && !hasLocal) {
      if (widget.showPlayOverlay && (_isVideo || _isAudio)) {
        return SizedBox(
          width: widget.width,
          height: widget.height,
          child: Stack(
            clipBehavior: Clip.none,
            children: [
              _fallbackTile(),
              Positioned(
                right: 3,
                bottom: 3,
                child: Container(
                  width: 20,
                  height: 20,
                  decoration: BoxDecoration(
                    color: Colors.black.withValues(alpha: 0.62),
                    shape: BoxShape.circle,
                    border: Border.all(
                      color: Colors.white.withValues(alpha: 0.45),
                      width: 0.8,
                    ),
                  ),
                  alignment: Alignment.center,
                  child: AppleIcon(
                    AppleIcons.playArrow,
                    size: 11,
                    color: Colors.white,
                  ),
                ),
              ),
            ],
          ),
        );
      }
      return _fallbackTile();
    }

    final badgeText = _badgeLabel();
    return Container(
      width: widget.width,
      height: widget.height,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(widget.radius),
        border: Border.all(
          color: p.dark
              ? Colors.white.withValues(alpha: 0.14)
              : Colors.black.withValues(alpha: 0.08),
          width: 0.6,
        ),
        boxShadow: [
          BoxShadow(
            color: Colors.black.withValues(alpha: p.dark ? 0.28 : 0.10),
            blurRadius: 8,
            offset: const Offset(0, 2),
          ),
        ],
      ),
      child: ClipRRect(
        borderRadius: BorderRadius.circular(widget.radius - 0.5),
        child: Stack(
          fit: StackFit.expand,
          children: [
            // Instant vibrant underlay so thumbnail is NEVER a blank grey box while loading or offline.
            _fallbackTile(),
            if (hasNet)
              Image.network(
                netUrl,
                fit: BoxFit.cover,
                filterQuality: FilterQuality.medium,
                gaplessPlayback: true,
                cacheWidth: (widget.width * 2.5).round(),
                frameBuilder: (_, child, frame, wasSync) {
                  if (wasSync) return child;
                  return AnimatedOpacity(
                    opacity: frame == null ? 0.0 : 1.0,
                    duration: const Duration(milliseconds: 180),
                    curve: AurexMotion.easeSpring,
                    child: child,
                  );
                },
                errorBuilder: (_, __, ___) {
                  if (!_netFailed) {
                    WidgetsBinding.instance.addPostFrameCallback((_) {
                      if (!mounted) return;
                      setState(() => _netFailed = true);
                      _maybeLoadLocalThumb();
                    });
                  }
                  return const SizedBox.shrink();
                },
              )
            else if (hasLocal)
              Image.file(
                File(_localPath!),
                fit: BoxFit.cover,
                cacheWidth: 256,
                filterQuality: FilterQuality.medium,
                gaplessPlayback: true,
                errorBuilder: (_, __, ___) => const SizedBox.shrink(),
              ),
            if (widget.showPlayOverlay && (_isVideo || _isAudio))
              Center(
                child: Container(
                  width: 24,
                  height: 24,
                  decoration: BoxDecoration(
                    color: Colors.black.withValues(alpha: 0.54),
                    shape: BoxShape.circle,
                    border: Border.all(
                      color: Colors.white.withValues(alpha: 0.35),
                      width: 0.7,
                    ),
                  ),
                  alignment: Alignment.center,
                  child: AppleIcon(
                    AppleIcons.playArrow,
                    size: 13,
                    color: Colors.white,
                  ),
                ),
              ),
            if (badgeText.isNotEmpty && widget.showQualityBadge)
              Positioned(
                left: 0,
                right: 0,
                bottom: 0,
                height: 16,
                child: DecoratedBox(
                  decoration: BoxDecoration(
                    gradient: LinearGradient(
                      begin: Alignment.topCenter,
                      end: Alignment.bottomCenter,
                      colors: [
                        Colors.transparent,
                        Colors.black.withValues(alpha: 0.68),
                      ],
                    ),
                  ),
                ),
              ),
            if (badgeText.isNotEmpty && widget.showQualityBadge)
              Positioned(
                right: 3,
                bottom: 2.5,
                child: Container(
                  padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 1),
                  decoration: BoxDecoration(
                    color: Colors.black.withValues(alpha: 0.65),
                    borderRadius: BorderRadius.circular(4),
                  ),
                  child: Text(
                    badgeText,
                    style: const TextStyle(
                      color: Colors.white,
                      fontSize: 8,
                      fontWeight: FontWeight.w800,
                      letterSpacing: 0.2,
                      height: 1.05,
                    ),
                  ),
                ),
              ),
            if (widget.showProgressBar &&
                (widget.item.status == DlStatus.running ||
                    widget.item.status == DlStatus.merging))
              Positioned(
                left: 0,
                right: 0,
                bottom: 0,
                child: LinearProgressIndicator(
                  value: widget.item.status == DlStatus.merging
                      ? null
                      : (widget.item.totalBytes > 0 ||
                              widget.item.hlsTotalSegments > 0
                          ? widget.item.progress.clamp(0.0, 1.0)
                          : null),
                  minHeight: 2.2,
                  backgroundColor: Colors.black.withValues(alpha: 0.35),
                  valueColor: AlwaysStoppedAnimation<Color>(accent),
                ),
              ),
          ],
        ),
      ),
    );
  }

  String _badgeLabel() {
    final q = widget.item.qualityLabel.trim();
    if (q.isNotEmpty) return q.length > 6 ? q.substring(0, 6) : q;
    if (widget.item.isAudioOnly) return 'M4A';
    return '';
  }
}
