import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_controller.dart';
import '../core/browser_models.dart';
import '../core/extractors/image_extractor.dart';
import '../core/native_bridge.dart';
import '../theme/apple_icons.dart';
import '../theme/aurex_components.dart';
import '../theme/aurex_theme.dart';
import '../theme/drag_select.dart';

class PageImageGallerySheet extends StatefulWidget {
  final BrowserController ctrl;
  final BrowserTab tab;
  final List<PageImageItem>? initialImages;
  final List<String> extraUrls;

  const PageImageGallerySheet({
    super.key,
    required this.ctrl,
    required this.tab,
    this.initialImages,
    this.extraUrls = const [],
  });

  @override
  State<PageImageGallerySheet> createState() => _PageImageGallerySheetState();
}

class _PageImageGallerySheetState extends State<PageImageGallerySheet> {
  static const List<String> _allFilters = ['ALL', 'HD', 'JPG', 'PNG', 'WEBP', 'GIF'];

  bool _loading = true;
  bool _downloading = false;
  String _filter = 'ALL';
  List<PageImageItem> _images = const [];
  final Set<String> _selectedUrls = <String>{};
  final DragSelectController<String> _dragSelect = DragSelectController<String>();
  final ScrollController _scrollCtrl = ScrollController();

  @override
  void initState() {
    super.initState();
    final init = widget.initialImages;
    if (init != null && init.isNotEmpty) {
      _images = init;
      _loading = false;
    } else {
      _harvest();
    }
  }

  @override
  void dispose() {
    _dragSelect.dispose();
    _scrollCtrl.dispose();
    super.dispose();
  }

  Future<void> _harvest() async {
    AurexHaptics.tick();
    setState(() {
      _loading = true;
      _selectedUrls.clear();
    });
    final list = await widget.ctrl.harvestPageImages(widget.tab, extraUrls: widget.extraUrls);
    if (!mounted) return;
    setState(() {
      _images = list;
      _loading = false;
    });
  }

  List<PageImageItem> _matchingFilter(String filter) {
    if (filter == 'ALL') return _images;
    if (filter == 'HD') {
      return _images.where((i) => i.width >= 600 || i.height >= 600 || i.pixelArea == 0).toList();
    }
    return _images.where((i) => i.format.toUpperCase() == filter).toList();
  }

  int _countForFilter(String filter) {
    if (filter == 'ALL') return _images.length;
    if (filter == 'HD') {
      return _images.where((i) => i.width >= 600 || i.height >= 600 || i.pixelArea == 0).length;
    }
    return _images.where((i) => i.format.toUpperCase() == filter).length;
  }

  void _toggleSelect(PageImageItem item) {
    AurexHaptics.tick();
    setState(() {
      if (_selectedUrls.contains(item.url)) {
        _selectedUrls.remove(item.url);
      } else {
        _selectedUrls.add(item.url);
      }
    });
  }

  void _toggleSelectAll(List<PageImageItem> visible) {
    AurexHaptics.tick();
    setState(() {
      final allSelected = visible.isNotEmpty && visible.every((i) => _selectedUrls.contains(i.url));
      if (allSelected) {
        for (final i in visible) {
          _selectedUrls.remove(i.url);
        }
      } else {
        for (final i in visible) {
          _selectedUrls.add(i.url);
        }
      }
    });
  }

  Future<void> _downloadSelected(List<PageImageItem> targets) async {
    if (targets.isEmpty || _downloading) return;
    AurexHaptics.success();
    setState(() => _downloading = true);
    final count = await ImageExtractor.batchDownloadImages(
      widget.ctrl.downloads,
      targets,
      pageTitle: widget.tab.displayTitle,
    );
    if (!mounted) return;
    setState(() => _downloading = false);
    widget.ctrl.notify(count == 1 ? 'Downloading image…' : 'Downloading $count images…');
    Navigator.pop(context);
  }

  void _showPreview(PageImageItem item, Color accent) {
    AurexHaptics.windowOpen();
    final zoomCtrl = TransformationController();
    showAurexModalSheet<void>(
      context: context,
      builder: (ctx) {
        final p = AurexPalette.of(ctx);
        final host = hostOfUrl(item.url).replaceFirst('www.', '');
        return SafeArea(
          child: Padding(
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 12),
            child: GlassSurface(
              radius: kSheetRadius,
              variant: GlassVariant.liquid,
              padding: const EdgeInsets.fromLTRB(14, 10, 14, 14),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  const SheetHandle(),
                  Row(
                    children: [
                      Expanded(
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              item.alt.isNotEmpty ? item.alt : 'Image · ${item.format}',
                              style: TextStyle(color: p.textPrimary, fontSize: 15, fontWeight: FontWeight.w700),
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                            ),
                            const SizedBox(height: 1.5),
                            Text(
                              [
                                item.resolutionLabel,
                                item.format,
                                if (host.isNotEmpty) host,
                              ].join(' · '),
                              style: TextStyle(
                                color: p.textSecondary,
                                fontSize: 12,
                                fontFeatures: const [FontFeature.tabularFigures()],
                              ),
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                            ),
                          ],
                        ),
                      ),
                      const SizedBox(width: 8),
                      GlassCircleButton(
                        icon: AppleIcons.close,
                        semanticLabel: 'Close preview',
                        size: 44,
                        iconSize: 17,
                        onTap: () => Navigator.pop(ctx),
                      ),
                    ],
                  ),
                  const SizedBox(height: 10),
                  ClipRRect(
                    borderRadius: BorderRadius.circular(18),
                    child: Container(
                      width: double.infinity,
                      constraints: const BoxConstraints(minHeight: 200, maxHeight: 380),
                      color: Colors.black.withAlpha(p.dark ? 185 : 225),
                      child: GestureDetector(
                        onDoubleTap: () {
                          AurexHaptics.tick();
                          final curScale = zoomCtrl.value.getMaxScaleOnAxis();
                          zoomCtrl.value = curScale > 1.25
                              ? Matrix4.identity()
                              : (Matrix4.identity()
                                ..setEntry(0, 0, 2.2)
                                ..setEntry(1, 1, 2.2));
                        },
                        child: InteractiveViewer(
                          transformationController: zoomCtrl,
                          minScale: 1.0,
                          maxScale: 5.0,
                          child: Center(
                            child: CachedPageImageView(item: item, fit: BoxFit.contain, fullRes: true),
                          ),
                        ),
                      ),
                    ),
                  ),
                  const SizedBox(height: 12),
                  Row(
                    children: [
                      GlassIconButton(
                        icon: AppleIcons.copy,
                        semanticLabel: 'Copy image link',
                        size: 44,
                        iconSize: 18,
                        onTap: () {
                          AurexHaptics.tick();
                          Clipboard.setData(ClipboardData(text: item.url));
                          widget.ctrl.notify('Image link copied');
                        },
                      ),
                      const SizedBox(width: 8),
                      GlassIconButton(
                        icon: AppleIcons.share,
                        semanticLabel: 'Share image link',
                        size: 44,
                        iconSize: 18,
                        onTap: () {
                          AurexHaptics.tick();
                          unawaited(NativeBridge.shareText(item.url));
                        },
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: GlassPrimaryButton(
                          text: 'Download full-res',
                          icon: AppleIcons.download,
                          accentColor: accent,
                          onTap: () async {
                            Navigator.pop(ctx);
                            await _downloadSelected([item]);
                          },
                        ),
                      ),
                    ],
                  ),
                ],
              ),
            ),
          ),
        );
      },
    ).whenComplete(zoomCtrl.dispose);
  }

  @override
  Widget build(BuildContext context) {
    final ctrl = widget.ctrl;
    final p = AurexPalette.of(context);
    final accent = widget.tab.incognito ? const Color(0xFFBF5AF2) : ctrl.accentColor;
    final counts = <String, int>{for (final f in _allFilters) f: _countForFilter(f)};
    final activeFilters = _allFilters.where((f) => f == 'ALL' || (counts[f] ?? 0) > 0 || f == _filter).toList();
    final visible = _matchingFilter(_filter);
    final selectedItems = _images.where((i) => _selectedUrls.contains(i.url)).toList();
    final allVisibleSelected = visible.isNotEmpty && visible.every((i) => _selectedUrls.contains(i.url));

    final hasFilters = !_loading && _images.isNotEmpty;
    final topPad = AurexGlassScaffold.scrollTopPadding(
      context,
      hasSubtitle: true,
      extraHeight: hasFilters ? 46.0 : 0.0,
    );
    final botPad = MediaQuery.paddingOf(context).bottom + 96;
    return AurexGlassScaffold(
      title: 'Page Images',
      subtitle: _loading
          ? 'Scanning high-res images…'
          : '${visible.length} found${selectedItems.isNotEmpty ? " · ${selectedItems.length} selected" : ""}',
      onClose: () => Navigator.pop(context),
      dark: p.dark,
      pureOled: ctrl.pureOled,
      privateMode: widget.tab.incognito,
      wallpaperId: ctrl.wallpaperId,
      trailing: [
        GlassCircleButton(
          icon: AppleIcons.refresh,
          semanticLabel: 'Rescan images',
          size: 38,
          iconSize: 17,
          onTap: _loading ? () {} : _harvest,
        ),
        if (!_loading && visible.isNotEmpty) ...[
          const SizedBox(width: 6),
          GlassPillButton(
            text: allVisibleSelected ? 'Clear' : 'Select all',
            accentColor: accent,
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 9),
            onTap: () => _toggleSelectAll(visible),
          ),
        ],
      ],
      headerExtra: !hasFilters
          ? null
          : SizedBox(
              height: 40,
              child: ListView.separated(
                cacheExtent: 640,
                padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 2),
                scrollDirection: Axis.horizontal,
                itemCount: activeFilters.length,
                separatorBuilder: (_, __) => const SizedBox(width: 6),
                itemBuilder: (_, idx) {
                  final f = activeFilters[idx];
                  final active = _filter == f;
                  final cnt = counts[f] ?? 0;
                  final label = f == 'ALL' ? 'All ($cnt)' : '$f ($cnt)';
                  return GlowPress(
                    onTap: () {
                      AurexHaptics.tick();
                      setState(() => _filter = f);
                    },
                    radius: 99,
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 13),
                      alignment: Alignment.center,
                      decoration: BoxDecoration(
                        color: active ? accent : p.surfaceVariant,
                        borderRadius: BorderRadius.circular(99),
                        border: Border.all(
                          color: active ? accent : p.separator,
                          width: 0.6,
                        ),
                      ),
                      child: Text(
                        label,
                        style: TextStyle(
                          color: active ? Colors.white : p.textPrimary,
                          fontSize: 12,
                          fontWeight: FontWeight.w600,
                          fontFeatures: const [FontFeature.tabularFigures()],
                        ),
                      ),
                    ),
                  );
                },
              ),
            ),
      bottomOverlay: (!_loading && visible.isNotEmpty)
          ? Positioned(
              left: 16,
              right: 16,
              bottom: MediaQuery.paddingOf(context).bottom + 12,
              child: GlassPrimaryButton(
                text: _downloading
                    ? 'Queueing…'
                    : (selectedItems.isNotEmpty
                        ? 'Download ${selectedItems.length} selected'
                        : 'Download all (${visible.length})'),
                icon: AppleIcons.download,
                accentColor: accent,
                enabled: !_downloading,
                onTap: () => _downloadSelected(selectedItems.isNotEmpty ? selectedItems : visible),
              ),
            )
          : null,
      body: _loading
                    ? Center(
                        child: GlassSurface(
                          radius: kCardRadius,
                          variant: GlassVariant.grouped,
                          useBlur: false,
                          padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 20),
                          child: Column(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              CircularProgressIndicator(color: accent, strokeWidth: 2.5),
                              const SizedBox(height: 12),
                              Text('Extracting full-res images…', style: TextStyle(color: p.textSecondary, fontSize: 13)),
                            ],
                          ),
                        ),
                      )
                    : visible.isEmpty
                        ? Center(
                            child: Padding(
                              padding: const EdgeInsets.all(24),
                              child: GlassSurface(
                                radius: kCardRadius,
                                variant: GlassVariant.grouped,
                                useBlur: false,
                                padding: const EdgeInsets.symmetric(horizontal: 20, vertical: 22),
                                child: Column(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    AppleIcon(AppleIcons.image, size: 32, color: p.textSecondary),
                                    const SizedBox(height: 10),
                                    Text(
                                      _images.isEmpty
                                          ? 'No downloadable images found on this page yet.'
                                          : 'No $_filter images match this filter.',
                                      textAlign: TextAlign.center,
                                      style: TextStyle(color: p.textSecondary, fontSize: 13.5, height: 1.35),
                                    ),
                                    const SizedBox(height: 14),
                                    GlassPillButton(
                                      text: _images.isEmpty ? 'Retry scan' : 'Show all (${_images.length})',
                                      icon: _images.isEmpty ? AppleIcons.refresh : AppleIcons.image,
                                      accent: true,
                                      accentColor: accent,
                                      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 11),
                                      onTap: _images.isEmpty
                                          ? _harvest
                                          : () {
                                              AurexHaptics.tick();
                                              setState(() => _filter = 'ALL');
                                            },
                                    ),
                                  ],
                                ),
                              ),
                            ),
                          )
                        : DragSelectRegion<String>(
                            controller: _dragSelect,
                            scrollController: _scrollCtrl,
                            axis: DragSelectAxis.grid,
                            orderedIds: visible.map((e) => e.url).toList(growable: false),
                            onStrokeEnd: () => setState(() {}),
                            onApply: (url, select) {
                              setState(() {
                                if (select) {
                                  _selectedUrls.add(url);
                                } else {
                                  _selectedUrls.remove(url);
                                }
                              });
                            },
                            child: GridView.builder(
                            controller: _scrollCtrl,
                            cacheExtent: 640,
                            physics: _dragSelect.isDragging
                                ? const NeverScrollableScrollPhysics()
                                : const AurexBouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
                            padding: EdgeInsets.fromLTRB(14, topPad, 14, botPad),
                            itemCount: visible.length,
                            gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
                              crossAxisCount: 3,
                              crossAxisSpacing: 8,
                              mainAxisSpacing: 8,
                              childAspectRatio: 0.92,
                            ),
                            itemBuilder: (_, idx) {
                              final item = visible[idx];
                              final sel = _selectedUrls.contains(item.url);
                              return AnimatedScale(
                                key: _dragSelect.keyFor(item.url),
                                scale: sel ? 0.94 : 1.0,
                                duration: AurexMotion.fast,
                                curve: AurexMotion.easeSpring,
                                child: GlowPress(
                                onTap: () => _toggleSelect(item),
                                onLongPress: () {
                                  final pre = Set<String>.from(_selectedUrls);
                                  final adding = !sel;
                                  setState(() {
                                    if (adding) {
                                      _selectedUrls.add(item.url);
                                    } else {
                                      _selectedUrls.remove(item.url);
                                    }
                                  });
                                  _dragSelect.startStroke(item.url, adding: adding, preStrokeSelected: pre);
                                },
                                radius: 14,
                                child: Container(
                                  decoration: BoxDecoration(
                                    color: p.surfaceVariant,
                                    borderRadius: BorderRadius.circular(14),
                                    border: Border.all(
                                      color: sel ? accent : p.separator,
                                      width: sel ? 2.0 : 0.6,
                                    ),
                                  ),
                                  clipBehavior: Clip.antiAlias,
                                  child: Stack(
                                    fit: StackFit.expand,
                                    children: [
                                      CachedPageImageView(item: item, fit: BoxFit.cover),
                                      Positioned(
                                        top: 6,
                                        right: 6,
                                        child: SelectDot(selected: sel, accent: accent, size: 20),
                                      ),
                                      Positioned(
                                        top: 4,
                                        left: 4,
                                        child: GestureDetector(
                                          behavior: HitTestBehavior.opaque,
                                          onTap: () => _showPreview(item, accent),
                                          child: Container(
                                            width: 28,
                                            height: 28,
                                            decoration: BoxDecoration(
                                              color: Colors.black.withAlpha(145),
                                              shape: BoxShape.circle,
                                            ),
                                            child: Center(
                                              child: AppleIcon(AppleIcons.fullscreen, size: 13, color: Colors.white),
                                            ),
                                          ),
                                        ),
                                      ),
                                      Positioned(
                                        left: 5,
                                        bottom: 5,
                                        child: Container(
                                          padding: const EdgeInsets.symmetric(horizontal: 5.5, vertical: 2),
                                          decoration: BoxDecoration(
                                            color: Colors.black.withAlpha(170),
                                            borderRadius: BorderRadius.circular(6),
                                          ),
                                          child: Text(
                                            item.resolutionLabel,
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
                              );
                            },
                          ),
                          ),
    );
  }
}

class CachedPageImageView extends StatefulWidget {
  final PageImageItem item;
  final BoxFit fit;
  final bool fullRes;

  const CachedPageImageView({
    super.key,
    required this.item,
    this.fit = BoxFit.cover,
    this.fullRes = false,
  });

  @override
  State<CachedPageImageView> createState() => _CachedPageImageViewState();
}

class _CachedPageImageViewState extends State<CachedPageImageView> {
  Uint8List? _bytes;
  bool _failed = false;

  String get _targetUrl => widget.fullRes ? widget.item.url : widget.item.previewUrl;

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void didUpdateWidget(covariant CachedPageImageView oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.item.url != widget.item.url || oldWidget.fullRes != widget.fullRes) {
      _bytes = null;
      _failed = false;
      _load();
    }
  }

  Future<void> _load() async {
    final hit = AurexImageCache.instance.peekRam(_targetUrl);
    if (hit != null) {
      if (mounted) setState(() => _bytes = hit);
      return;
    }
    final data = await AurexImageCache.instance.fetch(
      _targetUrl,
      referer: widget.item.referer,
      ua: widget.item.ua,
      cookie: widget.item.cookie,
    );
    if (!mounted) return;
    setState(() {
      _bytes = data;
      _failed = data == null;
    });
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final b = _bytes;
    if (b != null) {
      return Image.memory(
        b,
        fit: widget.fit,
        gaplessPlayback: true,
        cacheWidth: widget.fullRes ? null : 320,
        errorBuilder: (_, __, ___) => Center(child: AppleIcon(AppleIcons.image, size: 22, color: p.textTertiary)),
      );
    }
    if (_failed) {
      return Center(child: AppleIcon(AppleIcons.image, size: 22, color: p.textTertiary));
    }
    return Container(
      color: p.surfaceVariant,
      alignment: Alignment.center,
      child: SizedBox(
        width: 16,
        height: 16,
        child: CircularProgressIndicator(strokeWidth: 1.8, color: p.textTertiary),
      ),
    );
  }
}
