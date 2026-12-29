import 'dart:async';
import 'package:flutter/material.dart';
import '../core/browser_models.dart';
import '../core/engines/favicon_engine.dart';
import 'aurex_theme.dart';

/// Exact 9 Daybreak icon gradients from Kotlin `Components.kt` (`DAYBREAK_ICON_FILLS`).
const List<List<Color>> kDaybreakIconFills = [
  [Color(0xFF4DA3FF), Color(0xFF0A6CFF)],
  [Color(0xFFFF6B5E), Color(0xFFF0322A)],
  [Color(0xFFFFB340), Color(0xFFFF8A00)],
  [Color(0xFF5DDB7E), Color(0xFF22B14C)],
  [Color(0xFF5AD2E8), Color(0xFF1E9DB8)],
  [Color(0xFF6C6F7A), Color(0xFF3A3C45)],
  [Color(0xFF7F7DF0), Color(0xFF4745C9)],
  [Color(0xFFC77DF0), Color(0xFF9340C9)],
  [Color(0xFFFF7A9C), Color(0xFFF0305F)],
];

final RegExp _kBadgeAlnumRe = RegExp(r'[A-Za-z0-9]');

/// Exact Flutter port of `SiteBadge` backed by root-rebuilt `FaviconEngine`
/// (permanent disk cache + zero-flicker `MemoryImage` LRU + parallel PNG race).
class FaviconAvatar extends StatefulWidget {
  final String url;
  final String fallbackLetter;
  final Color fallbackColor;
  final double size;

  const FaviconAvatar({
    super.key,
    required this.url,
    required this.fallbackLetter,
    this.fallbackColor = const Color(0xFF0A84FF),
    this.size = 38,
  });

  @override
  State<FaviconAvatar> createState() => _FaviconAvatarState();
}

class _FaviconAvatarState extends State<FaviconAvatar> {
  static int _colorIndexFor(String cleanHost) {
    var sum = 0;
    for (var i = 0; i < cleanHost.length; i++) {
      sum += cleanHost.codeUnitAt(i);
    }
    return sum.abs() % kDaybreakIconFills.length;
  }

  static String _firstGlyph(String fallback, String host) {
    final cleanHost = host.trim().replaceFirst(RegExp(r'^(www\.|m\.)', caseSensitive: false), '');
    for (final s in [cleanHost, fallback.trim()]) {
      for (var i = 0; i < s.length; i++) {
        final ch = s[i];
        if (_kBadgeAlnumRe.hasMatch(ch)) return ch.toUpperCase();
      }
    }
    return '•';
  }

  void _ensure(String host) {
    if (host.isEmpty) return;
    if (FaviconEngine.instance.cachedImage(host) == null) {
      unawaited(FaviconEngine.instance.ensureLoaded(host));
    }
  }

  @override
  Widget build(BuildContext context) {
    final dark = AurexPalette.of(context).dark;
    final cleanHost = FaviconEngine.hostKey(
      widget.url.contains('://') ? widget.url : hostOfUrl(widget.url),
    );
    final size = widget.size;
    final radius = size * 0.26;
    final innerRadius = size * 0.16;
    final gradColors = kDaybreakIconFills[_colorIndexFor(cleanHost)];
    final letter = _firstGlyph(widget.fallbackLetter, cleanHost);

    _ensure(cleanHost);

    Widget monogram() => Container(
          width: size,
          height: size,
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(radius),
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              colors: gradColors,
            ),
            border: Border.all(
              color: Colors.white.withAlpha(dark ? 96 : 120),
              width: dark ? 0.9 : 1.0,
            ),
          ),
          foregroundDecoration: BoxDecoration(
            borderRadius: BorderRadius.circular(radius),
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              stops: const [0.0, 0.45, 1.0],
              colors: [
                Colors.white.withAlpha(61),
                Colors.transparent,
                Colors.black.withAlpha(31),
              ],
            ),
          ),
          alignment: Alignment.center,
          child: Text(
            letter,
            style: TextStyle(
              color: Colors.white,
              fontSize: size * 0.44,
              fontWeight: FontWeight.w600,
              height: 1.0,
            ),
          ),
        );

    final shadow = BoxShadow(
      color: dark ? Colors.black.withAlpha(115) : const Color(0xFF1E2A5E).withAlpha(42),
      blurRadius: dark ? 10 : 8,
      offset: const Offset(0, 3),
    );

    if (cleanHost.isEmpty) {
      return Container(
        decoration: BoxDecoration(borderRadius: BorderRadius.circular(radius), boxShadow: [shadow]),
        child: monogram(),
      );
    }

    final dpr = MediaQuery.maybeDevicePixelRatioOf(context) ?? 2.5;
    final iconLogical = size * 0.72;
    final cachePx = (iconLogical * dpr).round().clamp(48, 192);

    return ValueListenableBuilder<int>(
      valueListenable: FaviconEngine.instance.listenableFor(cleanHost),
      builder: (_, __, ___) {
        final MemoryImage? img = FaviconEngine.instance.cachedImage(cleanHost);
        if (img == null) {
          return Container(
            decoration: BoxDecoration(borderRadius: BorderRadius.circular(radius), boxShadow: [shadow]),
            child: monogram(),
          );
        }
        return Container(
          width: size,
          height: size,
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(radius),
            boxShadow: [shadow],
            gradient: dark
                ? const LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    stops: [0.0, 0.5, 1.0],
                    colors: [Color(0xA3343D5C), Color(0xB8242B43), Color(0xD1181D30)],
                  )
                : const LinearGradient(
                    begin: Alignment.topCenter,
                    end: Alignment.bottomCenter,
                    colors: [Color(0xE0FFFFFF), Color(0xBDEEF3FE)],
                  ),
            border: Border.all(
              color: dark ? Colors.white.withAlpha(64) : const Color(0xFF28325A).withAlpha(30),
              width: dark ? 0.9 : 1.0,
            ),
          ),
          foregroundDecoration: BoxDecoration(
            borderRadius: BorderRadius.circular(radius),
            gradient: LinearGradient(
              begin: Alignment.topCenter,
              end: Alignment.bottomCenter,
              stops: const [0.0, 0.45],
              colors: [Colors.white.withAlpha(41), Colors.transparent],
            ),
          ),
          alignment: Alignment.center,
          child: ClipRRect(
            borderRadius: BorderRadius.circular(innerRadius),
            child: Image(
              image: ResizeImage.resizeIfNeeded(cachePx, cachePx, img),
              width: iconLogical,
              height: iconLogical,
              fit: BoxFit.contain,
              filterQuality: FilterQuality.high,
              isAntiAlias: true,
              gaplessPlayback: true,
              errorBuilder: (_, __, ___) => monogram(),
            ),
          ),
        );
      },
    );
  }
}

/// Alias matching Kotlin `SiteBadge(host, size, letter)`.
class SiteBadge extends StatelessWidget {
  final String host;
  final double size;
  final String letter;

  const SiteBadge({
    super.key,
    required this.host,
    this.size = 38,
    this.letter = '',
  });

  @override
  Widget build(BuildContext context) {
    return FaviconAvatar(
      url: host.startsWith('http') ? host : 'https://$host',
      fallbackLetter: letter.isNotEmpty ? letter : host,
      size: size,
    );
  }
}
