import 'dart:typed_data';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/doc_parser.dart';
import '../core/native_bridge.dart';
import 'glass_theme.dart';

class OfflineDocViewerScreen extends StatefulWidget {
  final ParsedDocument document;
  final double glowStrength;

  const OfflineDocViewerScreen({
    super.key,
    required this.document,
    this.glowStrength = 1.0,
  });

  @override
  State<OfflineDocViewerScreen> createState() => _OfflineDocViewerScreenState();
}

class _OfflineDocViewerScreenState extends State<OfflineDocViewerScreen> {
  // Reader / Text state
  double _fontSize = 15.5;

  // PPTX Presentation state
  late final PageController _slideCtrl;
  int _slideIdx = 0;
  bool _presentationMode = false;

  // XLSX / CSV Sheet state
  int _sheetIdx = 0;

  // Native Android PDF state
  int _pdfPageCount = 0;
  int _pdfPageIdx = 0;
  Uint8List? _pdfPagePng;
  bool _pdfLoading = false;

  @override
  void initState() {
    super.initState();
    _slideCtrl = PageController();
    if (widget.document.kind == ParsedDocKind.pdf) {
      _initPdf();
    }
  }

  @override
  void dispose() {
    _slideCtrl.dispose();
    if (_presentationMode) {
      SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
    }
    super.dispose();
  }

  Future<void> _initPdf() async {
    setState(() => _pdfLoading = true);
    final count = await NativeBridge.renderPdfInfo(widget.document.rawBytes);
    if (!mounted) return;
    setState(() => _pdfPageCount = count);
    if (count > 0) {
      await _loadPdfPage(0);
    } else {
      setState(() => _pdfLoading = false);
    }
  }

  Future<void> _loadPdfPage(int idx) async {
    setState(() {
      _pdfLoading = true;
      _pdfPageIdx = idx;
    });
    final png = await NativeBridge.renderPdfPage(idx);
    if (!mounted) return;
    setState(() {
      _pdfPagePng = png;
      _pdfLoading = false;
    });
  }

  void _togglePresentationMode() {
    setState(() => _presentationMode = !_presentationMode);
    if (_presentationMode) {
      SystemChrome.setEnabledSystemUIMode(SystemUiMode.immersiveSticky);
    } else {
      SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
    }
  }

  void _goSlide(int delta) {
    final total = widget.document.slides.length;
    if (total == 0) return;
    final next = (_slideIdx + delta).clamp(0, total - 1);
    if (next == _slideIdx) return;
    _slideCtrl.animateToPage(
      next,
      duration: const Duration(milliseconds: 240),
      curve: Curves.easeOutCubic,
    );
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final doc = widget.document;

    return Scaffold(
      backgroundColor: Colors.transparent,
      body: DaybreakBackdrop(
        glowStrength: widget.glowStrength,
        child: SafeArea(
          bottom: !_presentationMode,
          child: Column(
            children: [
              // Top Bar (hidden in fullscreen PPTX presentation mode)
              if (!_presentationMode)
                Padding(
                  padding: const EdgeInsets.fromLTRB(14, 10, 14, 10),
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
                          children: [
                            Text(
                              doc.fileName,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: TextStyle(color: p.textPrimary, fontSize: 16, fontWeight: FontWeight.w700),
                            ),
                            Text(
                              'Offline ${doc.kind.name.toUpperCase()} Viewer',
                              style: TextStyle(color: p.textSecondary, fontSize: 11.5),
                            ),
                          ],
                        ),
                      ),
                      if (doc.kind == ParsedDocKind.pptx) ...[
                        TintedGlassButton(
                          label: 'Present',
                          icon: Icons.slideshow_rounded,
                          height: 38,
                          onTap: _togglePresentationMode,
                        ),
                      ] else if (doc.kind == ParsedDocKind.docx || doc.kind == ParsedDocKind.text) ...[
                        GlassIconButton(
                          icon: Icons.text_decrease_rounded,
                          size: 36,
                          iconSize: 18,
                          onTap: () => setState(() => _fontSize = (_fontSize - 1.5).clamp(11.0, 26.0)),
                        ),
                        const SizedBox(width: 6),
                        GlassIconButton(
                          icon: Icons.text_increase_rounded,
                          size: 36,
                          iconSize: 18,
                          onTap: () => setState(() => _fontSize = (_fontSize + 1.5).clamp(11.0, 26.0)),
                        ),
                      ],
                    ],
                  ),
                ),

              // Main Document Body
              Expanded(child: _buildBody(context, p, doc)),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildBody(BuildContext context, AurexPalette p, ParsedDocument doc) {
    switch (doc.kind) {
      case ParsedDocKind.pdf:
        return _buildPdfBody(p);
      case ParsedDocKind.pptx:
        return _buildPptxBody(p, doc.slides);
      case ParsedDocKind.xlsx:
      case ParsedDocKind.csv:
        return _buildSpreadsheetBody(p, doc.sheets);
      case ParsedDocKind.docx:
      case ParsedDocKind.text:
        return _buildTextBody(p, doc.paragraphs);
    }
  }

  Widget _buildPdfBody(AurexPalette p) {
    if (_pdfPageCount == 0 && !_pdfLoading) {
      return Center(
        child: Padding(
          padding: const EdgeInsets.all(24),
          child: GlassCard(
            radius: AurexRadii.card,
            padding: const EdgeInsets.all(22),
            child: Text(
              'Native PDF rendering uses Android PdfRenderer. On Desktop, open PDFs directly in an Aurex Browser tab.',
              textAlign: TextAlign.center,
              style: TextStyle(color: p.textSecondary, fontSize: 14),
            ),
          ),
        ),
      );
    }
    return Column(
      children: [
        Expanded(
          child: Center(
            child: _pdfLoading || _pdfPagePng == null
                ? CircularProgressIndicator(color: p.accent)
                : InteractiveViewer(
                    minScale: 1.0,
                    maxScale: 4.0,
                    child: Padding(
                      padding: const EdgeInsets.all(12),
                      child: ClipRRect(
                        borderRadius: BorderRadius.circular(16),
                        child: Image.memory(_pdfPagePng!, fit: BoxFit.contain, gaplessPlayback: true),
                      ),
                    ),
                  ),
          ),
        ),
        if (_pdfPageCount > 1)
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 6, 16, 14),
            child: GlassCard(
              radius: AurexRadii.capsule,
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  GlassIconButton(
                    icon: Icons.chevron_left_rounded,
                    size: 36,
                    iconSize: 22,
                    onTap: _pdfPageIdx > 0 ? () => _loadPdfPage(_pdfPageIdx - 1) : null,
                  ),
                  Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 16),
                    child: Text(
                      'Page ${_pdfPageIdx + 1} / $_pdfPageCount',
                      style: TextStyle(color: p.textPrimary, fontSize: 13.5, fontWeight: FontWeight.w700),
                    ),
                  ),
                  GlassIconButton(
                    icon: Icons.chevron_right_rounded,
                    size: 36,
                    iconSize: 22,
                    onTap: _pdfPageIdx < _pdfPageCount - 1 ? () => _loadPdfPage(_pdfPageIdx + 1) : null,
                  ),
                ],
              ),
            ),
          ),
      ],
    );
  }

  Widget _buildPptxBody(AurexPalette p, List<ParsedSlide> slides) {
    return Stack(
      children: [
        Column(
          children: [
            Expanded(
              child: PageView.builder(
                controller: _slideCtrl,
                itemCount: slides.length,
                onPageChanged: (i) => setState(() => _slideIdx = i),
                itemBuilder: (_, idx) {
                  final s = slides[idx];
                  return Center(
                    child: Padding(
                      padding: EdgeInsets.all(_presentationMode ? 18 : 16),
                      child: ConstrainedBox(
                        constraints: const BoxConstraints(maxWidth: 820),
                        child: GlassCard(
                          radius: AurexRadii.card,
                          padding: const EdgeInsets.all(24),
                          child: SingleChildScrollView(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                Container(
                                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
                                  decoration: BoxDecoration(
                                    borderRadius: BorderRadius.circular(999),
                                    color: p.accent.withValues(alpha: 0.18),
                                  ),
                                  child: Text(
                                    'SLIDE ${s.index} OF ${slides.length}',
                                    style: TextStyle(color: p.accent, fontSize: 11, fontWeight: FontWeight.w800),
                                  ),
                                ),
                                const SizedBox(height: 14),
                                Text(
                                  s.title,
                                  style: TextStyle(
                                    color: p.textPrimary,
                                    fontSize: _presentationMode ? 24 : 20,
                                    fontWeight: FontWeight.w800,
                                    height: 1.25,
                                  ),
                                ),
                                const SizedBox(height: 14),
                                ...s.bullets.map((b) => Padding(
                                      padding: const EdgeInsets.only(bottom: 10),
                                      child: Row(
                                        crossAxisAlignment: CrossAxisAlignment.start,
                                        children: [
                                          Text('•  ', style: TextStyle(color: p.accent, fontSize: 16, fontWeight: FontWeight.bold)),
                                          Expanded(
                                            child: Text(
                                              b,
                                              style: TextStyle(
                                                color: p.textSecondary,
                                                fontSize: _presentationMode ? 17 : 15,
                                                height: 1.45,
                                              ),
                                            ),
                                          ),
                                        ],
                                      ),
                                    )),
                              ],
                            ),
                          ),
                        ),
                      ),
                    ),
                  );
                },
              ),
            ),
            // Slide Navigation Pill
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 4, 16, 16),
              child: GlassCard(
                radius: AurexRadii.capsule,
                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    GlassIconButton(
                      icon: Icons.chevron_left_rounded,
                      size: 38,
                      iconSize: 22,
                      onTap: _slideIdx > 0 ? () => _goSlide(-1) : null,
                    ),
                    Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 16),
                      child: Text(
                        '${_slideIdx + 1} / ${slides.length}',
                        style: TextStyle(color: p.textPrimary, fontSize: 14, fontWeight: FontWeight.w700),
                      ),
                    ),
                    GlassIconButton(
                      icon: Icons.chevron_right_rounded,
                      size: 38,
                      iconSize: 22,
                      onTap: _slideIdx < slides.length - 1 ? () => _goSlide(1) : null,
                    ),
                    if (_presentationMode) ...[
                      const SizedBox(width: 10),
                      GlassIconButton(
                        icon: Icons.fullscreen_exit_rounded,
                        size: 38,
                        iconSize: 20,
                        tint: p.accent,
                        onTap: _togglePresentationMode,
                      ),
                    ],
                  ],
                ),
              ),
            ),
          ],
        ),
      ],
    );
  }

  Widget _buildSpreadsheetBody(AurexPalette p, List<ParsedSheet> sheets) {
    final active = sheets[_sheetIdx.clamp(0, sheets.length - 1)];
    final maxCols = active.rows.fold<int>(0, (m, r) => r.length > m ? r.length : m);

    return Column(
      children: [
        if (sheets.length > 1)
          SizedBox(
            height: 36,
            child: ListView.builder(
              scrollDirection: Axis.horizontal,
              padding: const EdgeInsets.symmetric(horizontal: 14),
              itemCount: sheets.length,
              itemBuilder: (_, i) {
                final sel = i == _sheetIdx;
                return Padding(
                  padding: const EdgeInsets.only(right: 8),
                  child: GlowPress(
                    onTap: () => setState(() => _sheetIdx = i),
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 14),
                      alignment: Alignment.center,
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(999),
                        color: sel ? p.accent : p.glass.withValues(alpha: 0.7),
                        border: Border.all(color: sel ? Colors.white.withValues(alpha: 0.35) : p.separator),
                      ),
                      child: Text(
                        sheets[i].name,
                        style: TextStyle(color: sel ? Colors.white : p.textPrimary, fontSize: 12.5, fontWeight: FontWeight.w600),
                      ),
                    ),
                  ),
                );
              },
            ),
          ),
        const SizedBox(height: 8),
        Expanded(
          child: Padding(
            padding: const EdgeInsets.fromLTRB(12, 0, 12, 14),
            child: GlassCard(
              radius: AurexRadii.verticalCard,
              padding: const EdgeInsets.all(8),
              child: maxCols == 0
                  ? Center(child: Text('Empty sheet', style: TextStyle(color: p.textSecondary)))
                  : SingleChildScrollView(
                      scrollDirection: Axis.vertical,
                      child: SingleChildScrollView(
                        scrollDirection: Axis.horizontal,
                        child: Table(
                          defaultColumnWidth: const IntrinsicColumnWidth(),
                          border: TableBorder.all(color: p.separator, width: 0.7),
                          children: active.rows.asMap().entries.map((entry) {
                            final isHeader = entry.key == 0;
                            final row = entry.value;
                            return TableRow(
                              decoration: isHeader
                                  ? BoxDecoration(color: p.accent.withValues(alpha: p.dark ? 0.22 : 0.12))
                                  : null,
                              children: List.generate(maxCols, (ci) {
                                final text = ci < row.length ? row[ci] : '';
                                return Padding(
                                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                                  child: Text(
                                    text,
                                    style: TextStyle(
                                      color: p.textPrimary,
                                      fontSize: 13,
                                      fontWeight: isHeader ? FontWeight.w700 : FontWeight.w400,
                                    ),
                                  ),
                                );
                              }),
                            );
                          }).toList(),
                        ),
                      ),
                    ),
            ),
          ),
        ),
      ],
    );
  }

  Widget _buildTextBody(AurexPalette p, List<String> paragraphs) {
    return ListView.builder(
      padding: const EdgeInsets.fromLTRB(16, 4, 16, 32),
      physics: const BouncingScrollPhysics(),
      itemCount: paragraphs.length,
      itemBuilder: (_, idx) {
        final line = paragraphs[idx];
        final isHeading = line.startsWith('#') || (idx == 0 && line.length < 80);
        return Padding(
          padding: const EdgeInsets.only(bottom: 10),
          child: SelectableText(
            line.replaceFirst(RegExp(r'^#+\s*'), ''),
            style: TextStyle(
              color: p.textPrimary,
              fontSize: isHeading ? _fontSize + 3 : _fontSize,
              fontWeight: isHeading ? FontWeight.w700 : FontWeight.w400,
              height: 1.55,
            ),
          ),
        );
      },
    );
  }
}
