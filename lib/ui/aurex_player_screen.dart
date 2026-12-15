import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_inappwebview/flutter_inappwebview.dart';
import '../core/browser_controller.dart';
import '../core/native_bridge.dart';
import 'glass_theme.dart';

/// Built-in Aurex Media Player with Soul/MX-style Gesture Controls:
/// - Left vertical drag  -> Brightness (separate memory for Normal vs Private tabs!)
/// - Right vertical drag -> Volume (separate memory for Normal vs Private tabs!)
/// - Horizontal drag     -> Precise Seek preview
/// - Double-tap Left/Right -> -10s / +10s jump
/// - Native Android Picture-in-Picture (`enterPipMode`)
/// - Speed (`0.5x`..`2.5x`), Fit/Cover Zoom, Watch History auto-resume, and 1-tap Chunked Download.
class AurexPlayerScreen extends StatefulWidget {
  final BrowserController controller;
  final String mediaUrl;
  final String title;
  final String kind;
  final bool isPrivate;
  final double startPositionSec;

  const AurexPlayerScreen({
    super.key,
    required this.controller,
    required this.mediaUrl,
    required this.title,
    this.kind = 'mp4',
    this.isPrivate = false,
    this.startPositionSec = 0,
  });

  @override
  State<AurexPlayerScreen> createState() => _AurexPlayerScreenState();
}

class _AurexPlayerScreenState extends State<AurexPlayerScreen> {
  InAppWebViewController? _webCtrl;
  bool _playing = true;
  bool _controlsVisible = true;
  bool _coverFit = false;
  double _speed = 1.0;
  double _position = 0;
  double _duration = 0;

  double _brightness = 0.65;
  double _volume = 0.65;
  String? _hudLabel;
  IconData? _hudIcon;
  double? _hudProgress;

  Timer? _hideTimer;
  Timer? _hudTimer;
  Timer? _saveWatchTimer;

  // Gesture tracking
  String _dragAxis = ''; // 'bright' | 'vol' | 'seek'
  double _dragStartVal = 0;
  double _dragStartPos = 0;

  @override
  void initState() {
    super.initState();
    _brightness = widget.isPrivate
        ? widget.controller.privateVideoBrightness
        : widget.controller.normalVideoBrightness;
    _volume = widget.isPrivate
        ? widget.controller.privateVideoVolume
        : widget.controller.normalVideoVolume;
    _position = widget.startPositionSec;

    SystemChrome.setEnabledSystemUIMode(SystemUiMode.immersiveSticky);
    unawaited(NativeBridge.setBrightness(_brightness));
    unawaited(NativeBridge.setVolume(_volume));
    _resetAutoHide();

    _saveWatchTimer = Timer.periodic(const Duration(seconds: 6), (_) => _persistWatchProgress());
  }

  @override
  void dispose() {
    _hideTimer?.cancel();
    _hudTimer?.cancel();
    _saveWatchTimer?.cancel();
    unawaited(_persistWatchProgress());
    unawaited(widget.controller.saveVideoControls(
      isPrivate: widget.isPrivate,
      brightness: _brightness,
      volume: _volume,
    ));
    // Restore system auto-brightness & edge-to-edge UI
    unawaited(NativeBridge.setBrightness(-1.0));
    SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
    super.dispose();
  }

  Future<void> _persistWatchProgress() async {
    if (_position < 2) return;
    await widget.controller.recordWatchProgress(
      url: widget.mediaUrl,
      title: widget.title,
      kind: widget.kind,
      positionSec: _position,
      durationSec: _duration,
      isPrivate: widget.isPrivate,
    );
  }

  void _resetAutoHide() {
    _hideTimer?.cancel();
    _hideTimer = Timer(const Duration(seconds: 4), () {
      if (mounted && _playing) setState(() => _controlsVisible = false);
    });
  }

  void _showHud(IconData icon, String label, {double? progress}) {
    _hudTimer?.cancel();
    setState(() {
      _hudIcon = icon;
      _hudLabel = label;
      _hudProgress = progress;
    });
    _hudTimer = Timer(const Duration(milliseconds: 900), () {
      if (mounted) {
        setState(() {
          _hudLabel = null;
          _hudIcon = null;
          _hudProgress = null;
        });
      }
    });
  }

  String _fmtTime(double sec) {
    final s = sec.isFinite && sec > 0 ? sec.round() : 0;
    final h = s ~/ 3600;
    final m = (s % 3600) ~/ 60;
    final r = s % 60;
    if (h > 0) return '$h:${m.toString().padLeft(2, '0')}:${r.toString().padLeft(2, '0')}';
    return '${m.toString().padLeft(2, '0')}:${r.toString().padLeft(2, '0')}';
  }

  Future<void> _eval(String js) async {
    try {
      await _webCtrl?.evaluateJavascript(source: js);
    } catch (_) {}
  }

  Future<void> _togglePlay() async {
    HapticFeedback.selectionClick();
    await _eval('window.__axPlayer && window.__axPlayer.toggle();');
    setState(() => _playing = !_playing);
    _resetAutoHide();
  }

  Future<void> _seekTo(double targetSec) async {
    final clamped = _duration > 0 ? targetSec.clamp(0.0, _duration) : (targetSec < 0 ? 0.0 : targetSec);
    setState(() => _position = clamped);
    await _eval('window.__axPlayer && window.__axPlayer.seek($clamped);');
  }

  Future<void> _seekBy(double delta) async {
    HapticFeedback.lightImpact();
    final target = _position + delta;
    await _seekTo(target);
    _showHud(
      delta >= 0 ? Icons.forward_10_rounded : Icons.replay_10_rounded,
      '${delta >= 0 ? '+' : ''}${delta.round()}s',
    );
  }

  Future<void> _cycleSpeed() async {
    const speeds = [0.75, 1.0, 1.25, 1.5, 2.0, 2.5];
    final nextIdx = (speeds.indexOf(_speed) + 1) % speeds.length;
    setState(() => _speed = speeds[nextIdx]);
    await _eval('window.__axPlayer && window.__axPlayer.setSpeed($_speed);');
    _showHud(Icons.speed_rounded, '${_speed}x');
  }

  Future<void> _toggleFit() async {
    setState(() => _coverFit = !_coverFit);
    await _eval("window.__axPlayer && window.__axPlayer.setFit('${_coverFit ? 'cover' : 'contain'}');");
    _showHud(Icons.aspect_ratio_rounded, _coverFit ? 'Fill Screen' : 'Fit Screen');
  }

  String _buildPlayerHtml() {
    final safeUrl = jsonEncode(widget.mediaUrl);
    final isHls = widget.kind == 'hls' || widget.mediaUrl.toLowerCase().contains('.m3u8');
    final startSec = widget.startPositionSec;
    return '''<!doctype html>
<html>
<head>
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<style>
  html, body { margin:0; padding:0; width:100%; height:100%; background:#000; overflow:hidden; }
  video { width:100%; height:100%; object-fit:contain; background:#000; }
</style>
${isHls ? '<script src="https://cdn.jsdelivr.net/npm/hls.js@1.5.17/dist/hls.min.js"></script>' : ''}
</head>
<body>
<video id="v" playsinline autoplay preload="auto"></video>
<script>
(function() {
  var v = document.getElementById('v');
  var src = $safeUrl;
  var startAt = $startSec;
  if (${isHls ? 'true' : 'false'} && window.Hls && Hls.isSupported()) {
    var hls = new Hls({ enableWorker: true });
    hls.loadSource(src);
    hls.attachMedia(v);
    hls.on(Hls.Events.MANIFEST_PARSED, function() {
      if (startAt > 1) v.currentTime = startAt;
      v.play().catch(function(){});
    });
  } else {
    v.src = src;
    v.addEventListener('loadedmetadata', function() {
      if (startAt > 1 && isFinite(v.duration) && startAt < v.duration - 2) {
        v.currentTime = startAt;
      }
      v.play().catch(function(){});
    });
  }
  function pushState() {
    try {
      if (window.flutter_inappwebview && window.flutter_inappwebview.callHandler) {
        window.flutter_inappwebview.callHandler('playerState', {
          pos: isFinite(v.currentTime) ? v.currentTime : 0,
          dur: isFinite(v.duration) ? v.duration : 0,
          paused: v.paused
        });
      }
    } catch (_) {}
  }
  v.addEventListener('timeupdate', pushState);
  v.addEventListener('play', pushState);
  v.addEventListener('pause', pushState);
  window.__axPlayer = {
    toggle: function() { if (v.paused) v.play().catch(function(){}); else v.pause(); },
    seek: function(sec) { if (isFinite(sec)) v.currentTime = sec; },
    setSpeed: function(r) { v.playbackRate = r; },
    setFit: function(mode) { v.style.objectFit = mode; },
    setVolume: function(vol) { v.volume = Math.max(0, Math.min(1, vol)); }
  };
})();
</script>
</body>
</html>''';
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final supportsWebView = kIsWeb || Platform.isAndroid || Platform.isIOS || Platform.isMacOS || Platform.isWindows;
    final screenW = MediaQuery.sizeOf(context).width;

    return Scaffold(
      backgroundColor: Colors.black,
      body: Stack(
        fit: StackFit.expand,
        children: [
          // Video Rendering Surface
          if (supportsWebView)
            InAppWebView(
              initialData: InAppWebViewInitialData(
                data: _buildPlayerHtml(),
                baseUrl: WebUri('https://aurex.local/'),
              ),
              initialSettings: InAppWebViewSettings(
                javaScriptEnabled: true,
                mediaPlaybackRequiresUserGesture: false,
                allowsInlineMediaPlayback: true,
                transparentBackground: false,
              ),
              onWebViewCreated: (ctrl) {
                _webCtrl = ctrl;
                ctrl.addJavaScriptHandler(
                  handlerName: 'playerState',
                  callback: (args) {
                    if (args.isNotEmpty && args.first is Map && mounted) {
                      final m = Map<String, dynamic>.from(args.first as Map);
                      final pos = (m['pos'] as num?)?.toDouble() ?? _position;
                      final dur = (m['dur'] as num?)?.toDouble() ?? _duration;
                      final paused = (m['paused'] as bool?) ?? !_playing;
                      if ((pos - _position).abs() >= 0.4 || dur != _duration || paused == _playing) {
                        setState(() {
                          _position = pos;
                          _duration = dur;
                          _playing = !paused;
                        });
                      }
                    }
                    return null;
                  },
                );
              },
            )
          else
            Center(
              child: Text(
                'Playing: ${widget.mediaUrl}',
                style: const TextStyle(color: Colors.white70),
              ),
            ),

          // 120 FPS Gesture Capture Layer (Tap, Double-Tap Seek, Vertical Brightness/Volume, Horizontal Seek)
          Positioned.fill(
            child: GestureDetector(
              behavior: HitTestBehavior.translucent,
              onTap: () {
                setState(() => _controlsVisible = !_controlsVisible);
                if (_controlsVisible) _resetAutoHide();
              },
              onDoubleTapDown: (details) {
                if (details.localPosition.dx < screenW * 0.42) {
                  _seekBy(-10);
                } else if (details.localPosition.dx > screenW * 0.58) {
                  _seekBy(10);
                } else {
                  _togglePlay();
                }
              },
              onVerticalDragStart: (d) {
                final leftHalf = d.localPosition.dx < screenW * 0.5;
                _dragAxis = leftHalf ? 'bright' : 'vol';
                _dragStartVal = leftHalf ? _brightness : _volume;
              },
              onVerticalDragUpdate: (d) {
                final delta = -d.delta.dy / 240.0;
                if (_dragAxis == 'bright') {
                  _brightness = (_brightness + delta).clamp(0.05, 1.0);
                  unawaited(NativeBridge.setBrightness(_brightness));
                  _showHud(
                    Icons.brightness_6_rounded,
                    'Brightness ${(_brightness * 100).round()}%',
                    progress: _brightness,
                  );
                } else if (_dragAxis == 'vol') {
                  _volume = (_volume + delta).clamp(0.0, 1.0);
                  unawaited(NativeBridge.setVolume(_volume));
                  unawaited(_eval('window.__axPlayer && window.__axPlayer.setVolume($_volume);'));
                  _showHud(
                    _volume <= 0.02 ? Icons.volume_off_rounded : Icons.volume_up_rounded,
                    'Volume ${(_volume * 100).round()}%',
                    progress: _volume,
                  );
                }
              },
              onHorizontalDragStart: (_) {
                _dragAxis = 'seek';
                _dragStartPos = _position;
              },
              onHorizontalDragUpdate: (d) {
                if (_dragAxis != 'seek') return;
                final next = (_position + d.delta.dx * 0.25).clamp(0.0, _duration > 0 ? _duration : 36000.0);
                setState(() => _position = next);
                final diff = (next - _dragStartPos).round();
                _showHud(
                  diff >= 0 ? Icons.fast_forward_rounded : Icons.fast_rewind_rounded,
                  '${_fmtTime(next)} (${diff >= 0 ? '+' : ''}${diff}s)',
                );
              },
              onHorizontalDragEnd: (_) {
                if (_dragAxis == 'seek') {
                  unawaited(_seekTo(_position));
                }
                _dragAxis = '';
              },
            ),
          ),

          // Center Live Gesture HUD Pill
          if (_hudLabel != null)
            Center(
              child: IgnorePointer(
                child: GlassCard(
                  radius: 20,
                  opacityOverride: 0.82,
                  padding: const EdgeInsets.symmetric(horizontal: 18, vertical: 12),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Icon(_hudIcon ?? Icons.info_outline_rounded, color: Colors.white, size: 26),
                      const SizedBox(height: 6),
                      Text(
                        _hudLabel!,
                        style: const TextStyle(color: Colors.white, fontSize: 13.5, fontWeight: FontWeight.w700),
                      ),
                      if (_hudProgress != null) ...[
                        const SizedBox(height: 7),
                        SizedBox(
                          width: 110,
                          child: ClipRRect(
                            borderRadius: BorderRadius.circular(999),
                            child: LinearProgressIndicator(
                              value: _hudProgress,
                              minHeight: 4.5,
                              backgroundColor: Colors.white24,
                              valueColor: AlwaysStoppedAnimation(p.accent),
                            ),
                          ),
                        ),
                      ],
                    ],
                  ),
                ),
              ),
            ),

          // Top & Bottom Liquid Glass Player Chrome
          if (_controlsVisible) ...[
            // Top Bar
            Positioned(
              left: 0,
              right: 0,
              top: 0,
              child: SafeArea(
                bottom: false,
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(14, 10, 14, 8),
                  child: Row(
                    children: [
                      GlassIconButton(
                        icon: Icons.chevron_left_rounded,
                        size: 40,
                        iconSize: 24,
                        onTap: () => Navigator.pop(context),
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Text(
                              widget.title,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(color: Colors.white, fontSize: 15, fontWeight: FontWeight.w700),
                            ),
                            Text(
                              widget.isPrivate
                                  ? 'Private Player · Separate Brightness/Volume'
                                  : 'Aurex Player · ${widget.kind.toUpperCase()}',
                              style: TextStyle(
                                color: widget.isPrivate ? p.purple : Colors.white70,
                                fontSize: 11,
                                fontWeight: FontWeight.w600,
                              ),
                            ),
                          ],
                        ),
                      ),
                      if (!kIsWeb && Platform.isAndroid) ...[
                        GlassIconButton(
                          icon: Icons.picture_in_picture_alt_rounded,
                          size: 38,
                          iconSize: 18,
                          tooltip: 'Picture-in-Picture',
                          onTap: () => NativeBridge.enterPipMode(width: 16, height: 9),
                        ),
                        const SizedBox(width: 7),
                      ],
                      GlassIconButton(
                        icon: Icons.download_rounded,
                        size: 38,
                        iconSize: 18,
                        tint: p.accent,
                        tooltip: 'Chunked Download',
                        onTap: () {
                          widget.controller.startDownload(widget.mediaUrl);
                          _showHud(Icons.download_done_rounded, 'Chunked download started');
                        },
                      ),
                    ],
                  ),
                ),
              ),
            ),

            // Center Play/Pause + ±10s Buttons
            Center(
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  GlassIconButton(
                    icon: Icons.replay_10_rounded,
                    size: 48,
                    iconSize: 24,
                    onTap: () => _seekBy(-10),
                  ),
                  const SizedBox(width: 22),
                  GlassIconButton(
                    icon: _playing ? Icons.pause_rounded : Icons.play_arrow_rounded,
                    size: 62,
                    iconSize: 34,
                    accent: true,
                    onTap: _togglePlay,
                  ),
                  const SizedBox(width: 22),
                  GlassIconButton(
                    icon: Icons.forward_10_rounded,
                    size: 48,
                    iconSize: 24,
                    onTap: () => _seekBy(10),
                  ),
                ],
              ),
            ),

            // Bottom Scrub Bar & Controls
            Positioned(
              left: 14,
              right: 14,
              bottom: MediaQuery.paddingOf(context).bottom + 14,
              child: GlassCard(
                radius: 22,
                opacityOverride: 0.78,
                padding: const EdgeInsets.fromLTRB(14, 8, 14, 10),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Row(
                      children: [
                        Text(_fmtTime(_position), style: const TextStyle(color: Colors.white, fontSize: 11.5, fontFamily: 'monospace')),
                        Expanded(
                          child: Slider(
                            value: _duration > 0 ? _position.clamp(0.0, _duration) : 0.0,
                            min: 0.0,
                            max: _duration > 0 ? _duration : 1.0,
                            activeColor: p.accent,
                            inactiveColor: Colors.white24,
                            onChanged: (v) => setState(() => _position = v),
                            onChangeEnd: (v) => _seekTo(v),
                          ),
                        ),
                        Text(_fmtTime(_duration), style: const TextStyle(color: Colors.white70, fontSize: 11.5, fontFamily: 'monospace')),
                      ],
                    ),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        GlowPress(
                          onTap: _cycleSpeed,
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 5),
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(999),
                              color: Colors.white.withValues(alpha: 0.12),
                            ),
                            child: Text('${_speed}x', style: const TextStyle(color: Colors.white, fontSize: 12, fontWeight: FontWeight.w700)),
                          ),
                        ),
                        Text(
                          'Swipe Left: Bright · Right: Vol · Horiz: Seek',
                          style: TextStyle(color: Colors.white.withValues(alpha: 0.60), fontSize: 10.5),
                        ),
                        GlowPress(
                          onTap: _toggleFit,
                          child: Container(
                            padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 5),
                            decoration: BoxDecoration(
                              borderRadius: BorderRadius.circular(999),
                              color: Colors.white.withValues(alpha: 0.12),
                            ),
                            child: Text(_coverFit ? 'Fill' : 'Fit', style: const TextStyle(color: Colors.white, fontSize: 12, fontWeight: FontWeight.w700)),
                          ),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }
}
