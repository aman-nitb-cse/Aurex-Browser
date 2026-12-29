import 'dart:io';
import 'package:flutter/material.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/engines/screenshot_engine.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/glass_fx.dart';

import 'package:liquid_glass_widgets/liquid_glass_widgets.dart' as lgw;
class ScreenshotPreviewScreen extends StatefulWidget {
  final BrowserController ctrl;
  final ShotResultData shot;

  const ScreenshotPreviewScreen({super.key, required this.ctrl, required this.shot});

  @override
  State<ScreenshotPreviewScreen> createState() => _ScreenshotPreviewScreenState();
}

class _ScreenshotPreviewScreenState extends State<ScreenshotPreviewScreen> {
  double _cropTop = 0.0;
  double _cropBottom = 1.0;
  bool _drawMode = false;
  bool _highlighter = false;
  ShotExportFormat _format = ShotExportFormat.png;
  Color _penColor = const Color(0xFFFF3B30);
  final List<ShotStroke> _strokes = [];
  final List<ShotStroke> _redoStack = [];
  ShotStroke? _activeStroke;
  bool _saving = false;
  bool _saved = false;
  bool _copying = false;
  bool _copied = false;
  bool _sharing = false;

  static const _penColors = [
    Color(0xFFFF3B30),
    Color(0xFFFFCC00),
    Color(0xFF34C759),
    Color(0xFF0A84FF),
    Color(0xFFFFFFFF),
    Color(0xFF111111),
  ];

  @override
  void initState() {
    super.initState();
    AurexHaptics.windowOpen();
  }

  @override
  void dispose() {
    AurexHaptics.windowClose();
    super.dispose();
  }

  void _markDirty() {
    if (_saved || _copied) {
      _saved = false;
      _copied = false;
    }
  }

  Future<Map<String, dynamic>> _renderEdited({required bool saveToGallery}) {
    return NativeBridge.saveEditedImage(
      path: widget.shot.path,
      top: _cropTop,
      bottom: _cropBottom,
      strokes: _strokes.map((s) => s.toMap()).toList(),
      saveToGallery: saveToGallery,
      asJpg: _format == ShotExportFormat.jpg,
    );
  }

  Future<void> _saveToGallery() async {
    if (_saving || _saved) return;
    setState(() => _saving = true);
    final res = await _renderEdited(saveToGallery: true);
    if (!mounted) return;
    setState(() {
      _saving = false;
      if (res['ok'] == true) _saved = true;
    });
    if (res['ok'] == true) {
      AurexHaptics.success();
      widget.ctrl.notify('Saved ${_format.label} to Gallery (Pictures/Aurex)');
    } else {
      widget.ctrl.notify((res['error'] as String?) ?? 'Failed to save screenshot');
    }
  }

  Future<void> _shareEdited() async {
    if (_sharing) return;
    setState(() => _sharing = true);
    final res = await _renderEdited(saveToGallery: false);
    if (!mounted) return;
    setState(() => _sharing = false);
    if (res['ok'] == true && res['path'] is String) {
      await NativeBridge.shareFile(res['path'] as String, mime: _format.mime);
    } else {
      widget.ctrl.notify((res['error'] as String?) ?? 'Failed to share screenshot');
    }
  }

  Future<void> _copyEdited() async {
    if (_copying) return;
    setState(() => _copying = true);
    final res = await _renderEdited(saveToGallery: false);
    var ok = false;
    if (res['ok'] == true && res['path'] is String) {
      ok = await NativeBridge.copyImageToClipboard(
        url: res['path'] as String,
        referer: '',
        incognito: false,
      );
    }
    if (!mounted) return;
    setState(() {
      _copying = false;
      if (ok) _copied = true;
    });
    if (ok) {
      AurexHaptics.success();
      widget.ctrl.notify('Screenshot copied to clipboard');
    } else {
      widget.ctrl.notify('Could not copy screenshot');
    }
  }

  void _retake() {
    final tab = widget.ctrl.focusedTab;
    Navigator.pop(context);
    widget.ctrl.startLongScreenshot(tab, fullPage: widget.shot.pages > 1);
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final accent = widget.ctrl.accentColor;
    final geom = ShotCropGeometry(
      widthPx: widget.shot.width,
      heightPx: widget.shot.height,
      topFrac: _cropTop,
      bottomFrac: _cropBottom,
    );
    final aspect = widget.shot.height > 0 && widget.shot.width > 0
        ? widget.shot.width / widget.shot.height
        : 0.5;

    return DaybreakBackdrop(
      dark: p.dark,
      pureOled: widget.ctrl.pureOled,
      wallpaperId: widget.ctrl.wallpaperId,
      child: Scaffold(
        backgroundColor: Colors.transparent,
        resizeToAvoidBottomInset: false,
        body: lgw.GlassBackdropGroup(
          child: Column(
            children: [
              AurexScreenHeader(
                title: widget.ctrl.t('Screenshot'),
                subtitle: geom.dimensionsLabel(pages: widget.shot.pages),
                frosted: true,
                onClose: () => Navigator.pop(context),
                  trailing: [
                    if (_strokes.isNotEmpty)
                      GlassIconButton(
                        icon: AppleIcons.undo,
                        semanticLabel: 'Undo stroke',
                        size: 36,
                        iconSize: 16,
                        filled: false,
                        onTap: () {
                          AurexHaptics.tick();
                          setState(() {
                            _redoStack.add(_strokes.removeLast());
                            _markDirty();
                          });
                        },
                      ),
                    if (_redoStack.isNotEmpty)
                      GlassIconButton(
                        icon: AppleIcons.redo,
                        semanticLabel: 'Redo stroke',
                        size: 36,
                        iconSize: 16,
                        filled: false,
                        onTap: () {
                          AurexHaptics.tick();
                          setState(() {
                            _strokes.add(_redoStack.removeLast());
                            _markDirty();
                          });
                        },
                      ),
                    GlowPress(
                      onTap: () {
                        AurexHaptics.tick();
                        setState(() {
                          _format = _format == ShotExportFormat.png
                              ? ShotExportFormat.jpg
                              : ShotExportFormat.png;
                          _markDirty();
                        });
                      },
                      radius: 99,
                      child: GlassSurface(
                        radius: 99,
                        variant: GlassVariant.tile,
                        tint: _format == ShotExportFormat.jpg ? accent : null,
                        useBlur: false,
                        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                        child: Text(
                          _format.label,
                          style: TextStyle(
                            color: _format == ShotExportFormat.jpg ? accent : p.textPrimary,
                            fontSize: 11.5,
                            fontWeight: FontWeight.w700,
                          ),
                        ),
                      ),
                    ),
                  ],
                ),
                if (widget.shot.limitNote != null)
                  Padding(
                    padding: const EdgeInsets.fromLTRB(14, 0, 14, 6),
                    child: GlassSurface(
                      radius: 14,
                      variant: GlassVariant.nested,
                      useBlur: false,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 7),
                      child: Row(
                        children: [
                          AppleIcon(AppleIcons.info, size: 14, color: accent),
                          const SizedBox(width: 8),
                          Expanded(
                            child: Text(
                              widget.shot.limitNote!,
                              style: TextStyle(color: p.textSecondary, fontSize: 12),
                            ),
                          ),
                        ],
                      ),
                    ),
                  ),
                Expanded(
                  child: SingleChildScrollView(
                    physics: _drawMode ? const NeverScrollableScrollPhysics() : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                    padding: const EdgeInsets.all(14),
                    child: Center(
                      child: LayoutBuilder(
                        builder: (context, box) {
                          final drawW = box.maxWidth.clamp(120.0, 420.0);
                          final drawH = (drawW / aspect).clamp(160.0, 64000.0);
                          final useStrips = widget.shot.stripPaths.length > 1;
                          return SizedBox(
                            width: drawW,
                            height: drawH,
                            child: GestureDetector(
                              onPanStart: !_drawMode
                                  ? null
                                  : (d) {
                                      final pt = Offset(
                                        (d.localPosition.dx / drawW).clamp(0.0, 1.0),
                                        (d.localPosition.dy / drawH).clamp(0.0, 1.0),
                                      );
                                      final st = ShotStroke(
                                        color: _penColor,
                                        widthFrac: _highlighter ? 0.032 : 0.009,
                                        alpha: _highlighter ? 115 : 255,
                                        normPoints: [pt],
                                      );
                                      setState(() {
                                        _activeStroke = st;
                                        _strokes.add(st);
                                        _redoStack.clear();
                                        _markDirty();
                                      });
                                    },
                              onPanUpdate: !_drawMode
                                  ? null
                                  : (d) {
                                      final st = _activeStroke;
                                      if (st == null) return;
                                      final pt = Offset(
                                        (d.localPosition.dx / drawW).clamp(0.0, 1.0),
                                        (d.localPosition.dy / drawH).clamp(0.0, 1.0),
                                      );
                                      setState(() => st.normPoints.add(pt));
                                    },
                              onPanEnd: !_drawMode ? null : (_) => _activeStroke = null,
                              child: ClipRRect(
                                borderRadius: BorderRadius.circular(18),
                                child: Stack(
                                  fit: StackFit.expand,
                                  children: [
                                    if (useStrips)
                                      SingleChildScrollView(
                                        physics: const NeverScrollableScrollPhysics(),
                                        child: Column(
                                          mainAxisSize: MainAxisSize.min,
                                          crossAxisAlignment: CrossAxisAlignment.stretch,
                                          children: [
                                            for (final stripPath in widget.shot.stripPaths)
                                              Image.file(
                                                File(stripPath),
                                                width: drawW,
                                                fit: BoxFit.fitWidth,
                                                cacheWidth: 1080,
                                                gaplessPlayback: true,
                                              ),
                                          ],
                                        ),
                                      )
                                    else
                                      Image.file(
                                        File(widget.shot.path),
                                        fit: BoxFit.fill,
                                        cacheWidth: 1080,
                                      ),
                                    CustomPaint(
                                      painter: _ShotOverlayPainter(
                                        strokes: _strokes,
                                        cropTop: _cropTop,
                                        cropBottom: _cropBottom,
                                        accent: accent,
                                      ),
                                    ),
                                  ],
                                ),
                              ),
                            ),
                          );
                        },
                      ),
                    ),
                  ),
                ),

                // Bottom Liquid Glass Tool & Action Dock (Kotlin ShotPreview parity)
                Padding(
                  padding: const EdgeInsets.fromLTRB(12, 4, 12, 14),
                  child: LiquidWindowDrag(
                    maxPullDp: 36,
                    dismissDir: LiquidDismissDir.down,
                    dismissThresholdDp: 68,
                    onDismiss: () => Navigator.pop(context),
                    child: GlassSurface(
                      radius: kCardRadius,
                      variant: GlassVariant.liquid,
                      padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          const GlassGrabber(),
                          Row(
                            children: [
                              Expanded(
                                child: GlassSegmented(
                                  options: [widget.ctrl.t('Crop'), 'Annotate'],
                                  selected: _drawMode ? 1 : 0,
                                  accent: accent,
                                  onSelect: (idx) => setState(() => _drawMode = idx == 1),
                                ),
                              ),
                              if (_drawMode) ...[
                                const SizedBox(width: 8),
                                AurexSectionActionPill(
                                  label: _highlighter ? 'Highlighter' : 'Pen',
                                  showChevron: false,
                                  accent: accent,
                                  onTap: () => setState(() => _highlighter = !_highlighter),
                                ),
                                if (_strokes.isNotEmpty) ...[
                                  const SizedBox(width: 6),
                                  GlassIconButton(
                                    icon: AppleIcons.delete,
                                    semanticLabel: 'Clear strokes',
                                    size: 34,
                                    iconSize: 15,
                                    filled: false,
                                    tint: p.badText,
                                    onTap: () {
                                      AurexHaptics.tick();
                                      setState(() {
                                        _strokes.clear();
                                        _redoStack.clear();
                                        _markDirty();
                                      });
                                    },
                                  ),
                                ],
                              ],
                            ],
                          ),
                          const SizedBox(height: 10),
                          if (!_drawMode) ...[
                            Row(
                              children: [
                                SizedBox(
                                  width: 48,
                                  child: Text('Top', style: TextStyle(color: p.textSecondary, fontSize: 12, fontWeight: FontWeight.w600)),
                                ),
                                Expanded(
                                  child: GlassSlider(
                                    value: _cropTop,
                                    min: 0.0,
                                    max: (_cropBottom - 0.05).clamp(0.05, 0.94),
                                    accent: accent,
                                    onChanged: (v) => setState(() {
                                      _cropTop = v;
                                      _markDirty();
                                    }),
                                  ),
                                ),
                                SizedBox(
                                  width: 34,
                                  child: Text(
                                    '${(_cropTop * 100).round()}%',
                                    textAlign: TextAlign.end,
                                    style: TextStyle(color: p.textTertiary, fontSize: 11),
                                  ),
                                ),
                              ],
                            ),
                            Row(
                              children: [
                                SizedBox(
                                  width: 48,
                                  child: Text('Bottom', style: TextStyle(color: p.textSecondary, fontSize: 12, fontWeight: FontWeight.w600)),
                                ),
                                Expanded(
                                  child: GlassSlider(
                                    value: _cropBottom,
                                    min: (_cropTop + 0.05).clamp(0.06, 0.95),
                                    max: 1.0,
                                    accent: accent,
                                    onChanged: (v) => setState(() {
                                      _cropBottom = v;
                                      _markDirty();
                                    }),
                                  ),
                                ),
                                SizedBox(
                                  width: 34,
                                  child: Text(
                                    '${(_cropBottom * 100).round()}%',
                                    textAlign: TextAlign.end,
                                    style: TextStyle(color: p.textTertiary, fontSize: 11),
                                  ),
                                ),
                              ],
                            ),
                            if (geom.hasCrop)
                              Align(
                                alignment: Alignment.centerRight,
                                child: GestureDetector(
                                  onTap: () {
                                    AurexHaptics.tick();
                                    setState(() {
                                      _cropTop = 0.0;
                                      _cropBottom = 1.0;
                                      _markDirty();
                                    });
                                  },
                                  child: Padding(
                                    padding: const EdgeInsets.only(top: 2, bottom: 2),
                                    child: Text(
                                      'Reset crop',
                                      style: TextStyle(color: accent, fontSize: 11.5, fontWeight: FontWeight.w600),
                                    ),
                                  ),
                                ),
                              ),
                          ] else ...[
                            Padding(
                              padding: const EdgeInsets.symmetric(vertical: 8),
                              child: Row(
                                mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                                children: _penColors.map((c) {
                                  final sel = c == _penColor;
                                  return GlowPress(
                                    onTap: () {
                                      AurexHaptics.tick();
                                      setState(() => _penColor = c);
                                    },
                                    radius: 15,
                                    child: Container(
                                      width: 30,
                                      height: 30,
                                      decoration: BoxDecoration(
                                        shape: BoxShape.circle,
                                        color: c,
                                        border: Border.all(
                                          color: sel ? accent : Colors.white54,
                                          width: sel ? 3.0 : 1.0,
                                        ),
                                      ),
                                    ),
                                  );
                                }).toList(),
                              ),
                            ),
                          ],
                          const SizedBox(height: 10),
                          // Action Row: Retake · Copy · Save · Share
                          Row(
                            children: [
                              GlassIconButton(
                                icon: AppleIcons.refresh,
                                semanticLabel: 'Retake screenshot',
                                size: 42,
                                iconSize: 18,
                                onTap: _retake,
                              ),
                              const SizedBox(width: 8),
                              GlassIconButton(
                                icon: _copied ? AppleIcons.check : AppleIcons.copy,
                                semanticLabel: 'Copy image',
                                size: 42,
                                iconSize: 18,
                                accentFill: _copied ? accent : null,
                                enabled: !_copying,
                                onTap: _copyEdited,
                              ),
                              const Spacer(),
                              GlassPillButton(
                                text: _saved
                                    ? 'Saved'
                                    : (_saving ? widget.ctrl.t('Waiting…') : widget.ctrl.t('Save')),
                                icon: _saved ? AppleIcons.check : AppleIcons.download,
                                enabled: !_saved && !_saving,
                                onTap: _saveToGallery,
                              ),
                              const SizedBox(width: 8),
                              GlassPillButton(
                                text: _sharing ? 'Sharing…' : widget.ctrl.t('Share'),
                                icon: AppleIcons.share,
                                accent: true,
                                accentColor: accent,
                                enabled: !_sharing,
                                onTap: _shareEdited,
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
    );
  }
}

class _ShotOverlayPainter extends CustomPainter {
  final List<ShotStroke> strokes;
  final double cropTop;
  final double cropBottom;
  final Color accent;
  final int strokeCount;
  final int totalPoints;

  _ShotOverlayPainter({
    required this.strokes,
    required this.cropTop,
    required this.cropBottom,
    required this.accent,
  })  : strokeCount = strokes.length,
        totalPoints = strokes.fold<int>(0, (sum, s) => sum + s.normPoints.length);

  @override
  void paint(Canvas canvas, Size size) {
    final dim = Paint()..color = Colors.black.withAlpha(155);
    if (cropTop > 0.005) {
      canvas.drawRect(Rect.fromLTWH(0, 0, size.width, size.height * cropTop), dim);
    }
    if (cropBottom < 0.995) {
      final y = size.height * cropBottom;
      canvas.drawRect(Rect.fromLTWH(0, y, size.width, size.height - y), dim);
    }
    final border = Paint()
      ..color = accent
      ..strokeWidth = 2.0
      ..style = PaintingStyle.stroke;
    canvas.drawRect(
      Rect.fromLTRB(1, size.height * cropTop, size.width - 1, size.height * cropBottom),
      border,
    );

    for (final s in strokes) {
      if (s.normPoints.length < 2) continue;
      final paint = Paint()
        ..color = s.color.withAlpha(s.alpha)
        ..strokeWidth = (size.width * s.widthFrac).clamp(3.0, 26.0)
        ..strokeCap = StrokeCap.round
        ..strokeJoin = StrokeJoin.round
        ..style = PaintingStyle.stroke;
      final path = Path();
      for (var i = 0; i < s.normPoints.length; i++) {
        final pt = Offset(s.normPoints[i].dx * size.width, s.normPoints[i].dy * size.height);
        if (i == 0) {
          path.moveTo(pt.dx, pt.dy);
        } else {
          path.lineTo(pt.dx, pt.dy);
        }
      }
      canvas.drawPath(path, paint);
    }
  }

  @override
  bool shouldRepaint(covariant _ShotOverlayPainter old) =>
      old.cropTop != cropTop ||
      old.cropBottom != cropBottom ||
      old.accent != accent ||
      old.strokeCount != strokeCount ||
      old.totalPoints != totalPoints;
}
