import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../core/browser_models.dart';
import '../core/native_bridge.dart';
import 'glass_theme.dart';

class ReaderViewScreen extends StatefulWidget {
  final ReaderArticle article;
  final double glowStrength;

  const ReaderViewScreen({
    super.key,
    required this.article,
    this.glowStrength = 1.0,
  });

  @override
  State<ReaderViewScreen> createState() => _ReaderViewScreenState();
}

class _ReaderViewScreenState extends State<ReaderViewScreen> {
  int _paperMode = 0; // 0 = Daybreak Dark, 1 = Sepia Paper, 2 = Crisp Light
  double _fontSize = 16.5;
  bool _serif = false;
  bool _bionic = false;

  // Built-in RSVP Speed Reader (200 - 600 WPM with Optimal Recognition Point highlight)
  bool _speedMode = false;
  bool _speedPlaying = false;
  bool _ttsPlaying = false;
  int _wpm = 320;
  int _wordIdx = 0;
  late final List<String> _words;
  Timer? _rsvpTimer;

  @override
  void initState() {
    super.initState();
    final allText = [
      widget.article.title,
      ...widget.article.blocks.map((b) => b.text),
    ].join(' ');
    _words = allText.split(RegExp(r'\s+')).where((w) => w.isNotEmpty).toList(growable: false);
  }

  @override
  void dispose() {
    _rsvpTimer?.cancel();
    if (_ttsPlaying) NativeBridge.ttsStop();
    super.dispose();
  }

  Future<void> _toggleListen() async {
    if (_ttsPlaying) {
      await NativeBridge.ttsStop();
      if (mounted) setState(() => _ttsPlaying = false);
      return;
    }
    final spoken = '${widget.article.title}. ${widget.article.blocks.map((b) => b.text).join(' ')}';
    final ok = await NativeBridge.ttsSpeak(spoken, rate: 1.0);
    if (!mounted) return;
    if (ok) {
      setState(() => _ttsPlaying = true);
      _toast('Listening to article…');
    } else {
      _toast('Offline TTS is supported natively on Android');
    }
  }

  void _toggleSpeedPlay() {
    if (_words.isEmpty) return;
    if (_speedPlaying) {
      _rsvpTimer?.cancel();
      setState(() => _speedPlaying = false);
      return;
    }
    if (_wordIdx >= _words.length - 1) _wordIdx = 0;
    setState(() => _speedPlaying = true);
    _scheduleNextWord();
  }

  void _scheduleNextWord() {
    _rsvpTimer?.cancel();
    if (!_speedPlaying || !mounted) return;
    final word = _words[_wordIdx];
    final baseMs = (60000 / _wpm).round();
    final extraMs = RegExp(r'[.!?;:]$').hasMatch(word)
        ? (baseMs * 0.85).round()
        : (word.endsWith(',') ? (baseMs * 0.35).round() : 0);
    _rsvpTimer = Timer(Duration(milliseconds: baseMs + extraMs), () {
      if (!mounted || !_speedPlaying) return;
      if (_wordIdx + 1 >= _words.length) {
        setState(() => _speedPlaying = false);
      } else {
        setState(() => _wordIdx++);
        _scheduleNextWord();
      }
    });
  }

  Widget _buildReadableText(String text, TextStyle style) {
    if (!_bionic) {
      return SelectableText(text, style: style);
    }
    final tokens = RegExp(r'\S+|\s+').allMatches(text).map((m) => m.group(0)!).toList(growable: false);
    final spans = <TextSpan>[];
    for (final tok in tokens) {
      if (tok.trim().isEmpty) {
        spans.add(TextSpan(text: tok));
      } else {
        final len = tok.length;
        final cut = len <= 2 ? 1 : (len <= 4 ? 2 : (len * 0.42).ceil());
        spans.add(TextSpan(
          text: tok.substring(0, cut),
          style: style.copyWith(fontWeight: FontWeight.w800),
        ));
        if (cut < len) {
          spans.add(TextSpan(text: tok.substring(cut), style: style));
        }
      }
    }
    return SelectableText.rich(TextSpan(style: style, children: spans));
  }

  void _toast(String msg) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(msg),
        behavior: SnackBarBehavior.floating,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
        duration: const Duration(seconds: 2),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final a = widget.article;

    final Color bg;
    final Color fg;
    final Color muted;
    final Color quoteBg;

    switch (_paperMode) {
      case 1: // Sepia Paper
        bg = const Color(0xFFF6EFE0);
        fg = const Color(0xFF2B2118);
        muted = const Color(0xFF6B5B4B);
        quoteBg = const Color(0xFFEBE0CB);
        break;
      case 2: // Crisp Light
        bg = const Color(0xFFF9FAFD);
        fg = const Color(0xFF141824);
        muted = const Color(0xFF566078);
        quoteBg = const Color(0xFFECEFF6);
        break;
      default: // Daybreak Dark
        bg = const Color(0xFF0D101B);
        fg = const Color(0xFFEDF1FA);
        muted = const Color(0xFF9AA5C2);
        quoteBg = const Color(0xFF191F32);
        break;
    }

    final fontFamily = _serif ? 'serif' : null;

    return Scaffold(
      backgroundColor: bg,
      body: SafeArea(
        bottom: false,
        child: Column(
          children: [
            // Top Reader Controls Bar
            Padding(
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
                      children: [
                        Text(
                          'Reader Mode',
                          style: TextStyle(color: fg, fontSize: 15.5, fontWeight: FontWeight.w700),
                        ),
                        Text(
                          '${a.siteName.isNotEmpty ? '${a.siteName} · ' : ''}${a.readMinutes} min read · ${a.wordCount} words',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(color: muted, fontSize: 11.5),
                        ),
                      ],
                    ),
                  ),
                  GlassIconButton(
                    icon: _ttsPlaying ? Icons.stop_circle_rounded : Icons.record_voice_over_rounded,
                    size: 36,
                    iconSize: 18,
                    tint: _ttsPlaying ? p.badText : p.textPrimary,
                    tooltip: _ttsPlaying ? 'Stop Listening' : 'Listen to Article (TTS)',
                    onTap: _toggleListen,
                  ),
                  const SizedBox(width: 6),
                  GlassIconButton(
                    icon: Icons.speed_rounded,
                    size: 36,
                    iconSize: 18,
                    tint: _speedMode ? p.accent : p.textPrimary,
                    tooltip: _speedMode ? 'Back to Article View' : 'RSVP Speed Reader',
                    onTap: () {
                      if (_speedPlaying) _toggleSpeedPlay();
                      setState(() => _speedMode = !_speedMode);
                    },
                  ),
                  const SizedBox(width: 6),
                  GlassIconButton(
                    icon: Icons.copy_rounded,
                    size: 36,
                    iconSize: 17,
                    tooltip: 'Copy Clean Article',
                    onTap: () {
                      Clipboard.setData(ClipboardData(text: a.toMarkdown()));
                      _toast('Article copied as Markdown ✓');
                    },
                  ),
                  const SizedBox(width: 6),
                  GlassIconButton(
                    icon: Icons.save_alt_rounded,
                    size: 36,
                    iconSize: 18,
                    tint: p.accent,
                    tooltip: 'Save Offline (.md)',
                    onTap: () async {
                      final slug = a.title.toLowerCase().replaceAll(RegExp(r'[^a-z0-9]+'), '_').replaceAll(RegExp(r'^_+|_+$'), '');
                      final name = '${slug.isNotEmpty ? slug.substring(0, slug.length > 36 ? 36 : slug.length) : 'article'}.md';
                      final saved = await NativeBridge.saveFileBytes(
                        fileName: name,
                        bytes: Uint8List.fromList(utf8.encode(a.toMarkdown())),
                        mime: 'text/markdown',
                      );
                      if (saved != null) _toast('Saved offline: $saved ✓');
                    },
                  ),
                ],
              ),
            ),

            // Compact Typography & Theme Strip
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 8),
              child: Row(
                children: [
                  _PaperDot(label: 'Dark', color: const Color(0xFF1A2034), textColor: Colors.white, selected: _paperMode == 0, onTap: () => setState(() => _paperMode = 0)),
                  const SizedBox(width: 6),
                  _PaperDot(label: 'Sepia', color: const Color(0xFFF3E6CE), textColor: const Color(0xFF3A2B1D), selected: _paperMode == 1, onTap: () => setState(() => _paperMode = 1)),
                  const SizedBox(width: 6),
                  _PaperDot(label: 'Light', color: Colors.white, textColor: const Color(0xFF141824), selected: _paperMode == 2, onTap: () => setState(() => _paperMode = 2)),
                  const Spacer(),
                  GestureDetector(
                    onTap: () => setState(() => _bionic = !_bionic),
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 6),
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(999),
                        color: _bionic ? p.accent : quoteBg,
                      ),
                      child: Text(
                        'Bionic',
                        style: TextStyle(color: _bionic ? Colors.white : fg, fontSize: 11.5, fontWeight: FontWeight.w800),
                      ),
                    ),
                  ),
                  const SizedBox(width: 5),
                  GestureDetector(
                    onTap: () => setState(() => _serif = !_serif),
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(999),
                        color: quoteBg,
                      ),
                      child: Text(
                        _serif ? 'Serif' : 'Sans',
                        style: TextStyle(color: fg, fontSize: 12, fontWeight: FontWeight.w700, fontFamily: fontFamily),
                      ),
                    ),
                  ),
                  const SizedBox(width: 6),
                  GestureDetector(
                    onTap: () => setState(() => _fontSize = (_fontSize - 1.5).clamp(13.0, 24.0)),
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                      decoration: BoxDecoration(borderRadius: BorderRadius.circular(999), color: quoteBg),
                      child: Text('A-', style: TextStyle(color: fg, fontSize: 12, fontWeight: FontWeight.w700)),
                    ),
                  ),
                  const SizedBox(width: 5),
                  GestureDetector(
                    onTap: () => setState(() => _fontSize = (_fontSize + 1.5).clamp(13.0, 24.0)),
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                      decoration: BoxDecoration(borderRadius: BorderRadius.circular(999), color: quoteBg),
                      child: Text('A+', style: TextStyle(color: fg, fontSize: 12, fontWeight: FontWeight.w700)),
                    ),
                  ),
                ],
              ),
            ),

            // RSVP Speed Reader View OR Clean Article View
            if (_speedMode)
              Expanded(
                child: Padding(
                  padding: const EdgeInsets.all(20),
                  child: Column(
                    mainAxisAlignment: MainAxisAlignment.center,
                    children: [
                      Text(
                        'RSVP SPEED READER · $_wpm WPM',
                        style: TextStyle(color: muted, fontSize: 11.5, fontWeight: FontWeight.w800, letterSpacing: 0.7),
                      ),
                      const SizedBox(height: 22),
                      Container(
                        width: double.infinity,
                        constraints: const BoxConstraints(maxWidth: 520),
                        padding: const EdgeInsets.symmetric(horizontal: 24, vertical: 38),
                        decoration: BoxDecoration(
                          borderRadius: BorderRadius.circular(26),
                          color: quoteBg,
                          border: Border.all(color: p.accent.withValues(alpha: 0.35)),
                        ),
                        alignment: Alignment.center,
                        child: _words.isEmpty
                            ? Text('No words available', style: TextStyle(color: muted))
                            : Builder(builder: (_) {
                                final w = _words[_wordIdx.clamp(0, _words.length - 1)];
                                final pivot = (w.length <= 1 ? 0 : (w.length / 3).floor()).clamp(0, w.length - 1);
                                return RichText(
                                  textAlign: TextAlign.center,
                                  text: TextSpan(
                                    style: TextStyle(
                                      fontSize: 34,
                                      fontWeight: FontWeight.w800,
                                      letterSpacing: 0.4,
                                      fontFamily: fontFamily,
                                      color: fg,
                                    ),
                                    children: [
                                      TextSpan(text: w.substring(0, pivot)),
                                      TextSpan(text: w[pivot], style: TextStyle(color: p.badText)),
                                      TextSpan(text: w.substring(pivot + 1)),
                                    ],
                                  ),
                                );
                              }),
                      ),
                      const SizedBox(height: 18),
                      SizedBox(
                        width: 340,
                        child: ClipRRect(
                          borderRadius: BorderRadius.circular(999),
                          child: LinearProgressIndicator(
                            value: _words.isEmpty ? 0 : (_wordIdx + 1) / _words.length,
                            minHeight: 5,
                            backgroundColor: muted.withValues(alpha: 0.2),
                            valueColor: AlwaysStoppedAnimation(p.accent),
                          ),
                        ),
                      ),
                      const SizedBox(height: 8),
                      Text(
                        'Word ${_words.isEmpty ? 0 : _wordIdx + 1} of ${_words.length}',
                        style: TextStyle(color: muted, fontSize: 12),
                      ),
                      const SizedBox(height: 20),
                      Row(
                        mainAxisAlignment: MainAxisAlignment.center,
                        children: [
                          GlassIconButton(
                            icon: Icons.replay_10_rounded,
                            size: 46,
                            iconSize: 22,
                            onTap: () => setState(() => _wordIdx = (_wordIdx - 15).clamp(0, _words.isEmpty ? 0 : _words.length - 1)),
                          ),
                          const SizedBox(width: 16),
                          GlassIconButton(
                            icon: _speedPlaying ? Icons.pause_rounded : Icons.play_arrow_rounded,
                            size: 58,
                            iconSize: 32,
                            accent: true,
                            onTap: _toggleSpeedPlay,
                          ),
                          const SizedBox(width: 16),
                          GlassIconButton(
                            icon: Icons.forward_10_rounded,
                            size: 46,
                            iconSize: 22,
                            onTap: () => setState(() => _wordIdx = (_wordIdx + 15).clamp(0, _words.isEmpty ? 0 : _words.length - 1)),
                          ),
                        ],
                      ),
                      const SizedBox(height: 18),
                      ConstrainedBox(
                        constraints: const BoxConstraints(maxWidth: 360),
                        child: Row(
                          children: [
                            Text('200', style: TextStyle(color: muted, fontSize: 11.5)),
                            Expanded(
                              child: Slider(
                                value: _wpm.toDouble(),
                                min: 200,
                                max: 600,
                                divisions: 16,
                                activeColor: p.accent,
                                onChanged: (v) => setState(() => _wpm = v.round()),
                              ),
                            ),
                            Text('600', style: TextStyle(color: muted, fontSize: 11.5)),
                          ],
                        ),
                      ),
                    ],
                  ),
                ),
              )
            else
            // Clean Article Content
            Expanded(
              child: Center(
                child: ConstrainedBox(
                  constraints: const BoxConstraints(maxWidth: 700),
                  child: ListView(
                    padding: const EdgeInsets.fromLTRB(20, 12, 20, 48),
                    physics: const BouncingScrollPhysics(),
                    children: [
                      SelectableText(
                        a.title,
                        style: TextStyle(
                          color: fg,
                          fontSize: _fontSize + 8,
                          fontWeight: FontWeight.w800,
                          height: 1.24,
                          letterSpacing: -0.4,
                          fontFamily: fontFamily,
                        ),
                      ),
                      if (a.byline.isNotEmpty) ...[
                        const SizedBox(height: 8),
                        Text(
                          a.byline,
                          style: TextStyle(color: muted, fontSize: 13, fontWeight: FontWeight.w600),
                        ),
                      ],
                      const SizedBox(height: 18),
                      Divider(height: 1, color: muted.withValues(alpha: 0.22)),
                      const SizedBox(height: 18),
                      if (a.blocks.isEmpty)
                        Text(
                          'Could not extract article text from this page.',
                          style: TextStyle(color: muted, fontSize: _fontSize),
                        )
                      else
                        ...a.blocks.map((b) {
                          if (b.type == 'h2') {
                            return Padding(
                              padding: const EdgeInsets.only(top: 16, bottom: 8),
                              child: SelectableText(
                                b.text,
                                style: TextStyle(
                                  color: fg,
                                  fontSize: _fontSize + 3.5,
                                  fontWeight: FontWeight.w700,
                                  height: 1.32,
                                  fontFamily: fontFamily,
                                ),
                              ),
                            );
                          }
                          if (b.type == 'quote') {
                            return Container(
                              margin: const EdgeInsets.only(bottom: 14),
                              padding: const EdgeInsets.fromLTRB(14, 12, 14, 12),
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(12),
                                color: quoteBg,
                                border: Border(left: BorderSide(color: p.accent, width: 3.5)),
                              ),
                              child: SelectableText(
                                b.text,
                                style: TextStyle(
                                  color: fg.withValues(alpha: 0.90),
                                  fontSize: _fontSize - 0.5,
                                  fontStyle: FontStyle.italic,
                                  height: 1.58,
                                  fontFamily: fontFamily,
                                ),
                              ),
                            );
                          }
                          if (b.type == 'code') {
                            return Container(
                              margin: const EdgeInsets.only(bottom: 14),
                              padding: const EdgeInsets.all(12),
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(12),
                                color: quoteBg,
                              ),
                              child: SelectableText(
                                b.text,
                                style: TextStyle(
                                  color: fg,
                                  fontSize: (_fontSize - 2.5).clamp(11.5, 18.0),
                                  fontFamily: 'monospace',
                                  height: 1.45,
                                ),
                              ),
                            );
                          }
                          if (b.type == 'li') {
                            return Padding(
                              padding: const EdgeInsets.only(bottom: 9, left: 6),
                              child: Row(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text('•  ', style: TextStyle(color: p.accent, fontSize: _fontSize, fontWeight: FontWeight.bold)),
                                  Expanded(
                                    child: SelectableText(
                                      b.text,
                                      style: TextStyle(color: fg, fontSize: _fontSize, height: 1.62, fontFamily: fontFamily),
                                    ),
                                  ),
                                ],
                              ),
                            );
                          }
                          return Padding(
                            padding: const EdgeInsets.only(bottom: 14),
                            child: _buildReadableText(
                              b.text,
                              TextStyle(
                                color: fg,
                                fontSize: _fontSize,
                                height: 1.68,
                                fontFamily: fontFamily,
                              ),
                            ),
                          );
                        }),
                    ],
                  ),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _PaperDot extends StatelessWidget {
  final String label;
  final Color color;
  final Color textColor;
  final bool selected;
  final VoidCallback onTap;

  const _PaperDot({
    required this.label,
    required this.color,
    required this.textColor,
    required this.selected,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return GestureDetector(
      onTap: onTap,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(999),
          color: color,
          border: Border.all(
            color: selected ? p.accent : Colors.grey.withValues(alpha: 0.35),
            width: selected ? 1.8 : 0.8,
          ),
        ),
        child: Text(
          label,
          style: TextStyle(color: textColor, fontSize: 11.5, fontWeight: FontWeight.w700),
        ),
      ),
    );
  }
}
