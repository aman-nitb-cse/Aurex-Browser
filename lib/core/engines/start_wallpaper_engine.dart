import 'dart:io';
import 'dart:math' as math;
import 'package:flutter/material.dart';
import 'package:path_provider/path_provider.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../aurex_prefs.dart';
import 'aurex_http.dart';
import 'media_url_utils.dart';
import '../../theme/apple_icons.dart';
import '../../theme/aurex_components.dart';
import '../../theme/aurex_theme.dart';

/// Normalized `[0..1]` crop rectangle matching Kotlin `StartWallpaper.kt` (`CropRect`).
class WallpaperCropRect {
  final double left;
  final double top;
  final double right;
  final double bottom;

  const WallpaperCropRect(this.left, this.top, this.right, this.bottom);

  static const full = WallpaperCropRect(0.0, 0.0, 1.0, 1.0);

  double get width => (right - left).clamp(0.05, 1.0);
  double get height => (bottom - top).clamp(0.05, 1.0);
  double get centerX => (left + right) * 0.5;
  double get centerY => (top + bottom) * 0.5;

  /// Converts crop center into Flutter `Alignment(-1..1, -1..1)` for lossless live preview.
  Alignment get alignment => Alignment(
        ((centerX * 2.0) - 1.0).clamp(-1.0, 1.0),
        ((centerY * 2.0) - 1.0).clamp(-1.0, 1.0),
      );

  /// Zoom factor implied by how tightly the crop box zooms into the source frame.
  double get scale => (1.0 / math.min(width, height)).clamp(1.0, 3.0);

  String encode() =>
      '${left.toStringAsFixed(5)},${top.toStringAsFixed(5)},${right.toStringAsFixed(5)},${bottom.toStringAsFixed(5)}';

  static WallpaperCropRect? decode(String? raw) {
    if (raw == null || raw.trim().isEmpty) return null;
    final parts = raw.split(',');
    if (parts.length != 4) return null;
    final l = double.tryParse(parts[0]);
    final t = double.tryParse(parts[1]);
    final r = double.tryParse(parts[2]);
    final b = double.tryParse(parts[3]);
    if (l == null || t == null || r == null || b == null) return null;
    if (r - l < 0.05 || b - t < 0.05) return null;
    return WallpaperCropRect(
      l.clamp(0.0, 0.95),
      t.clamp(0.0, 0.95),
      r.clamp(0.05, 1.0),
      b.clamp(0.05, 1.0),
    );
  }

  static WallpaperCropRect maxCentered(double imgW, double imgH, double targetAspect) {
    if (imgW <= 0 || imgH <= 0 || targetAspect <= 0) return full;
    final imgAspect = imgW / imgH;
    if (imgAspect > targetAspect) {
      final wFrac = (targetAspect / imgAspect).clamp(0.1, 1.0);
      final pad = (1.0 - wFrac) * 0.5;
      return WallpaperCropRect(pad, 0.0, 1.0 - pad, 1.0);
    } else {
      final hFrac = (imgAspect / targetAspect).clamp(0.1, 1.0);
      final pad = (1.0 - hFrac) * 0.5;
      return WallpaperCropRect(0.0, pad, 1.0, 1.0 - pad);
    }
  }

  WallpaperCropRect moved(double dxNorm, double dyNorm) {
    final w = width;
    final h = height;
    final nl = (left + dxNorm).clamp(0.0, 1.0 - w);
    final nt = (top + dyNorm).clamp(0.0, 1.0 - h);
    return WallpaperCropRect(nl, nt, nl + w, nt + h);
  }

  WallpaperCropRect zoomed(double factor) {
    final f = factor.clamp(0.4, 2.5);
    final nw = (width / f).clamp(0.25, 1.0);
    final nh = (height / f).clamp(0.25, 1.0);
    final cx = centerX;
    final cy = centerY;
    final nl = (cx - nw * 0.5).clamp(0.0, 1.0 - nw);
    final nt = (cy - nh * 0.5).clamp(0.0, 1.0 - nh);
    return WallpaperCropRect(nl, nt, nl + nw, nt + nh);
  }
}

/// Pure-Dart Start Page Wallpaper Manager matching Kotlin `StartWallpaper.kt`.
class StartWallpaperEngine extends ChangeNotifier {
  static final StartWallpaperEngine instance = StartWallpaperEngine._();
  StartWallpaperEngine._();

  static const String _prefPortRect = 'startWpPortRect_v1';
  static const String _prefLandRect = 'startWpLandRect_v1';
  static const int _maxDownloadBytes = 14 * 1024 * 1024;

  WallpaperCropRect portraitRect = WallpaperCropRect.full;
  WallpaperCropRect landscapeRect = WallpaperCropRect.full;
  bool _loaded = false;

  Future<void> load([SharedPreferences? sp]) async {
    if (_loaded) return;
    _loaded = true;
    final prefs = sp ?? await AurexPrefs.get();
    portraitRect = WallpaperCropRect.decode(prefs.getString(_prefPortRect)) ?? WallpaperCropRect.full;
    landscapeRect = WallpaperCropRect.decode(prefs.getString(_prefLandRect)) ?? WallpaperCropRect.full;
    notifyListeners();
  }

  WallpaperCropRect rectForOrientation({required bool landscape}) =>
      landscape ? landscapeRect : portraitRect;

  Future<void> saveCrops({WallpaperCropRect? portrait, WallpaperCropRect? landscape}) async {
    if (portrait != null) portraitRect = portrait;
    if (landscape != null) landscapeRect = landscape;
    final sp = await AurexPrefs.get();
    await sp.setString(_prefPortRect, portraitRect.encode());
    await sp.setString(_prefLandRect, landscapeRect.encode());
    notifyListeners();
  }

  Future<void> resetCrops() async {
    portraitRect = WallpaperCropRect.full;
    landscapeRect = WallpaperCropRect.full;
    final sp = await AurexPrefs.get();
    await sp.remove(_prefPortRect);
    await sp.remove(_prefLandRect);
    notifyListeners();
  }

  /// Downloads a remote image URL safely (with SSRF guard & 14 MB cap) as Start Page wallpaper.
  Future<String?> downloadWallpaperFromUrl(String url) async {
    if (!isSafePublicHttpUrl(url)) return null;
    try {
      final res = await AurexHttp.shared
          .get(Uri.parse(url))
          .timeout(const Duration(seconds: 12));
      if (res.statusCode != 200) return null;
      final ct = (res.headers['content-type'] ?? '').toLowerCase();
      if (!ct.startsWith('image/')) return null;
      final bytes = res.bodyBytes;
      if (bytes.length < 512 || bytes.length > _maxDownloadBytes) return null;
      final dir = await getApplicationSupportDirectory();
      final out = File('${dir.path}/start_wallpaper_remote.jpg');
      await out.writeAsBytes(bytes, flush: true);
      await resetCrops();
      return out.path;
    } catch (_) {
      return null;
    }
  }
}

/// Interactive Start Page Wallpaper Editor sheet (Preset picker + Custom photo/URL + Crop pan/zoom + Dim & Blur).
Future<void> showStartWallpaperEditorModal(
  BuildContext context, {
  required String currentPresetId,
  required String customImagePath,
  required double dim,
  required double blur,
  required Color accent,
  required Future<void> Function(String presetId) onSelectPreset,
  required Future<void> Function() onPickGallery,
  required Future<void> Function(String url) onApplyImageUrl,
  required Future<void> Function() onClearCustom,
  required void Function(double dim, double blur) onAdjustDimBlur,
}) async {
  AurexHaptics.windowOpen();
  var localPreset = currentPresetId;
  var localDim = dim;
  var localBlur = blur;
  var landscapeTab = false;
  var crop = StartWallpaperEngine.instance.rectForOrientation(landscape: false);
  final urlCtrl = TextEditingController();
  var downloading = false;

  await showAurexModalSheet<void>(
    context: context,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setSheet) {
        final p = AurexPalette.of(ctx);
        final hasCustom = customImagePath.isNotEmpty && File(customImagePath).existsSync();
        return SafeArea(
          child: Padding(
            padding: EdgeInsets.fromLTRB(12, 0, 12, 12 + MediaQuery.viewInsetsOf(ctx).bottom),
            child: GlassSurface(
              radius: kSheetRadius,
              variant: GlassVariant.liquid,
              padding: const EdgeInsets.fromLTRB(16, 10, 16, 16),
              child: SingleChildScrollView(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    const SheetHandle(),
                    AurexSectionHeader(title: 'Start Page Wallpaper', compact: true, accent: accent),
                    const SizedBox(height: 10),
                    // Preset Aurora Swatches
                    Row(
                      children: WallpaperPreset.all.map((wp) {
                        final selected = !hasCustom && localPreset == wp.id;
                        return Expanded(
                          child: Padding(
                            padding: const EdgeInsets.symmetric(horizontal: 4),
                            child: GlowPress(
                              onTap: () async {
                                localPreset = wp.id;
                                await onSelectPreset(wp.id);
                                setSheet(() {});
                              },
                              radius: 14,
                              child: Container(
                                height: 54,
                                decoration: BoxDecoration(
                                  borderRadius: BorderRadius.circular(14),
                                  gradient: LinearGradient(
                                    begin: Alignment.topLeft,
                                    end: Alignment.bottomRight,
                                    colors: p.dark ? [wp.dark1, wp.dark2, wp.dark3] : [wp.light1, wp.light2, wp.light3],
                                  ),
                                  border: Border.all(
                                    color: selected ? accent : Colors.white.withValues(alpha: 0.25),
                                    width: selected ? 2.2 : 0.8,
                                  ),
                                ),
                                alignment: Alignment.bottomCenter,
                                padding: const EdgeInsets.only(bottom: 5),
                                child: Text(
                                  wp.name,
                                  style: const TextStyle(
                                    color: Colors.white,
                                    fontSize: 10.5,
                                    fontWeight: FontWeight.w700,
                                    shadows: [Shadow(color: Color(0x99000000), blurRadius: 4)],
                                  ),
                                ),
                              ),
                            ),
                          ),
                        );
                      }).toList(),
                    ),
                    const SizedBox(height: 12),
                    // Custom Image Gallery + URL Actions
                    Row(
                      children: [
                        Expanded(
                          child: GlassPillButton(
                            text: 'Pick Photo',
                            icon: AppleIcons.image,
                            accent: true,
                            accentColor: accent,
                            onTap: () async {
                              Navigator.pop(ctx);
                              await onPickGallery();
                            },
                          ),
                        ),
                        if (hasCustom) ...[
                          const SizedBox(width: 8),
                          GlassPillButton(
                            text: 'Remove',
                            icon: AppleIcons.delete,
                            onTap: () async {
                              await onClearCustom();
                              if (ctx.mounted) Navigator.pop(ctx);
                            },
                          ),
                        ],
                      ],
                    ),
                    const SizedBox(height: 10),
                    GlassSurface(
                      radius: 14,
                      variant: GlassVariant.nested,
                      useBlur: false,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
                      child: Row(
                        children: [
                          Expanded(
                            child: TextField(
                              controller: urlCtrl,
                              style: TextStyle(color: p.textPrimary, fontSize: 13.5),
                              decoration: InputDecoration(
                                hintText: 'Or paste image https:// URL…',
                                hintStyle: TextStyle(color: p.textTertiary, fontSize: 13),
                                border: InputBorder.none,
                                isDense: true,
                              ),
                            ),
                          ),
                          GlassIconButton(
                            icon: downloading ? AppleIcons.refresh : AppleIcons.download,
                            semanticLabel: 'Load wallpaper URL',
                            size: 34,
                            iconSize: 16,
                            filled: false,
                            tint: accent,
                            onTap: () async {
                              final u = urlCtrl.text.trim();
                              if (u.isEmpty || downloading) return;
                              setSheet(() => downloading = true);
                              await onApplyImageUrl(u);
                              if (ctx.mounted) Navigator.pop(ctx);
                            },
                          ),
                        ],
                      ),
                    ),
                    if (hasCustom) ...[
                      const SizedBox(height: 12),
                      // Portrait / Landscape Interactive Pan-Crop Framing
                      GlassSegmented(
                        options: const ['Portrait Frame', 'Landscape Frame'],
                        selected: landscapeTab ? 1 : 0,
                        accent: accent,
                        onSelect: (idx) {
                          landscapeTab = idx == 1;
                          crop = StartWallpaperEngine.instance.rectForOrientation(landscape: landscapeTab);
                          setSheet(() {});
                        },
                      ),
                      const SizedBox(height: 10),
                      SizedBox(
                        height: 188,
                        child: Center(
                          child: GestureDetector(
                            onPanUpdate: (d) {
                              crop = crop.moved(-d.delta.dx / 220.0, -d.delta.dy / 220.0);
                              StartWallpaperEngine.instance.saveCrops(
                                portrait: landscapeTab ? null : crop,
                                landscape: landscapeTab ? crop : null,
                              );
                              setSheet(() {});
                            },
                            child: ClipRRect(
                              borderRadius: BorderRadius.circular(16),
                              child: AnimatedContainer(
                                duration: const Duration(milliseconds: 180),
                                curve: Curves.easeOutCubic,
                                width: landscapeTab ? 220 : 124,
                                height: landscapeTab ? 124 : 188,
                                child: Stack(
                                  fit: StackFit.expand,
                                  children: [
                                    Image.file(
                                      File(customImagePath),
                                      fit: BoxFit.cover,
                                      alignment: crop.alignment,
                                      cacheWidth: 512,
                                    ),
                                    ColoredBox(
                                      color: (p.dark ? Colors.black : Colors.white)
                                          .withValues(alpha: localDim.clamp(0.0, 0.75)),
                                    ),
                                    Center(
                                      child: Text(
                                        'Drag to frame',
                                        style: TextStyle(
                                          color: Colors.white.withValues(alpha: 0.85),
                                          fontSize: 11,
                                          fontWeight: FontWeight.w600,
                                          shadows: const [Shadow(color: Colors.black87, blurRadius: 6)],
                                        ),
                                      ),
                                    ),
                                  ],
                                ),
                              ),
                            ),
                          ),
                        ),
                      ),
                      const SizedBox(height: 12),
                      Text(
                        'Dim Overlay (${(localDim * 100).round()}%)',
                        style: TextStyle(color: p.textSecondary, fontSize: 12.5, fontWeight: FontWeight.w600),
                      ),
                      const SizedBox(height: 6),
                      GlassSlider(
                        value: (localDim / 0.75).clamp(0.0, 1.0),
                        accent: accent,
                        onChanged: (v) {
                          localDim = v * 0.75;
                          onAdjustDimBlur(localDim, localBlur);
                          setSheet(() {});
                        },
                      ),
                      const SizedBox(height: 10),
                      Text(
                        'Backdrop Blur (${localBlur.round()} px)',
                        style: TextStyle(color: p.textSecondary, fontSize: 12.5, fontWeight: FontWeight.w600),
                      ),
                      const SizedBox(height: 6),
                      GlassSlider(
                        value: (localBlur / 20.0).clamp(0.0, 1.0),
                        accent: accent,
                        onChanged: (v) {
                          localBlur = v * 20.0;
                          onAdjustDimBlur(localDim, localBlur);
                          setSheet(() {});
                        },
                      ),
                    ],
                  ],
                ),
              ),
            ),
          ),
        );
      },
    ),
  );
  disposeAfterRouteExit([urlCtrl]);
}
