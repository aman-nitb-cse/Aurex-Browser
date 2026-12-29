part of '../aurex_components.dart';

/// Instant RAM + SharedPreferences cache for the user's Google profile avatar.
/// Eliminates network latency and blank avatar circles on Settings / Cloud Backup open.
class GoogleAvatarCache {
  static final ValueNotifier<int> revision = ValueNotifier<int>(0);
  static final Map<String, Uint8List> _mem = <String, Uint8List>{};
  static final Set<String> _inflight = <String>{};
  static const String _kUrl = 'aurex_google_avatar_url_v1';
  static const String _kB64 = 'aurex_google_avatar_b64_v1';

  static String _optimizeUrl(String url) {
    final trimmed = url.trim();
    if (!trimmed.contains('googleusercontent.com')) return trimmed;
    final eq = trimmed.lastIndexOf('=');
    if (eq > 0 && trimmed.substring(eq).contains('s')) {
      return '${trimmed.substring(0, eq)}=s192-c';
    }
    return trimmed;
  }

  static Uint8List? getCachedSync(String url) {
    final key = url.trim();
    if (key.isEmpty) return null;
    final hit = _mem[key];
    if (hit != null) return hit;
    final sp = AurexPrefs.sync;
    if (sp == null) return null;
    if (sp.getString(_kUrl) != key) return null;
    final b64 = sp.getString(_kB64);
    if (b64 == null || b64.isEmpty) return null;
    try {
      final bytes = base64Decode(b64);
      if (bytes.isNotEmpty) {
        _mem[key] = bytes;
        return bytes;
      }
    } catch (_) {}
    return null;
  }

  static Future<void> prefetch(String url) async {
    final key = url.trim();
    if (!key.startsWith('http') || _inflight.contains(key)) return;
    if (getCachedSync(key) != null) return;
    _inflight.add(key);
    HttpClient? client;
    try {
      client = HttpClient()..connectionTimeout = const Duration(seconds: 6);
      final req = await client.getUrl(Uri.parse(_optimizeUrl(key)));
      req.followRedirects = true;
      final res = await req.close().timeout(const Duration(seconds: 8));
      if (res.statusCode == 200) {
        final builder = BytesBuilder(copy: false);
        await for (final chunk in res) {
          builder.add(chunk);
          if (builder.length > 512 * 1024) break;
        }
        final bytes = builder.takeBytes();
        if (bytes.isNotEmpty && bytes.length <= 512 * 1024) {
          _mem[key] = bytes;
          revision.value++;
          final sp = AurexPrefs.sync ?? await AurexPrefs.get();
          await sp.setString(_kUrl, key);
          await sp.setString(_kB64, base64Encode(bytes));
        }
      }
    } catch (_) {
    } finally {
      client?.close(force: true);
      _inflight.remove(key);
    }
  }
}

class GoogleAccountAvatar extends StatelessWidget {
  static final RegExp _alnumRe = RegExp(r'[A-Za-z0-9]');

  final bool connected;
  final String name;
  final String email;
  final String photoUrl;
  final double size;
  final bool showSyncDot;

  const GoogleAccountAvatar({
    super.key,
    required this.connected,
    required this.name,
    required this.email,
    required this.photoUrl,
    this.size = 52,
    this.showSyncDot = false,
  });

  String _initial() {
    for (final s in [name.trim(), email.trim()]) {
      for (var i = 0; i < s.length; i++) {
        final ch = s[i];
        if (_alnumRe.hasMatch(ch)) return ch.toUpperCase();
      }
    }
    return 'G';
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final acc = AurexGlassScope.of(context).accent;
    final lit = Color.lerp(acc, Colors.white, 0.24)!;

    if (!connected) {
      return Container(
        width: size,
        height: size,
        decoration: BoxDecoration(
          shape: BoxShape.circle,
          color: p.dark ? Colors.white.withAlpha(242) : Colors.white,
          border: Border.all(color: Colors.black.withAlpha(p.dark ? 28 : 18), width: 0.9),
          boxShadow: [BoxShadow(color: Colors.black.withAlpha(p.dark ? 44 : 18), blurRadius: 10, offset: const Offset(0, 3))],
        ),
        alignment: Alignment.center,
        child: GoogleBrandLogo(size: size * 0.54),
      );
    }

    Widget fallback() => Container(
          width: size,
          height: size,
          decoration: BoxDecoration(shape: BoxShape.circle, gradient: LinearGradient(begin: Alignment.topLeft, end: Alignment.bottomRight, colors: [lit, acc])),
          alignment: Alignment.center,
          child: Text(_initial(), style: TextStyle(color: Colors.white, fontSize: size * 0.42, fontWeight: FontWeight.w700, height: 1.0)),
        );

    final hasPhoto = photoUrl.startsWith('http');
    final avatarCore = Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        shape: BoxShape.circle,
        border: Border.all(color: Colors.white.withAlpha(p.dark ? 96 : 195), width: 1.2),
        boxShadow: [BoxShadow(color: acc.withAlpha(p.dark ? 68 : 48), blurRadius: 12, spreadRadius: -4, offset: const Offset(0, 4))],
      ),
      child: ClipOval(
        child: hasPhoto
            ? ValueListenableBuilder<int>(
                valueListenable: GoogleAvatarCache.revision,
                builder: (context, _, __) {
                  final cached = GoogleAvatarCache.getCachedSync(photoUrl);
                  if (cached != null) {
                    return Image.memory(
                      cached,
                      width: size,
                      height: size,
                      fit: BoxFit.cover,
                      cacheWidth: 192,
                      cacheHeight: 192,
                      gaplessPlayback: true,
                      errorBuilder: (_, __, ___) => fallback(),
                    );
                  }
                  unawaited(GoogleAvatarCache.prefetch(photoUrl));
                  return fallback();
                },
              )
            : fallback(),
      ),
    );

    if (!showSyncDot || !connected) return avatarCore;
    final dotSize = (size * 0.26).clamp(12.0, 16.0);
    return SizedBox(
      width: size,
      height: size,
      child: Stack(
        clipBehavior: Clip.none,
        children: [
          avatarCore,
          Positioned(
            right: 0,
            bottom: 0,
            child: Container(
              width: dotSize,
              height: dotSize,
              decoration: BoxDecoration(shape: BoxShape.circle, color: const Color(0xFF34C759), border: Border.all(color: p.dark ? const Color(0xFF1A1E30) : Colors.white, width: 2.0)),
            ),
          ),
        ],
      ),
    );
  }
}

/// Official 4-color Google 'G' vector mark (24x24 viewBox). Crisp at any DPI.
class GoogleBrandLogo extends StatelessWidget {
  final double size;
  const GoogleBrandLogo({super.key, this.size = 20});

  @override
  Widget build(BuildContext context) => RepaintBoundary(
        child: CustomPaint(size: Size.square(size), painter: const _GoogleGPainter()),
      );
}

class _GoogleGPainter extends CustomPainter {
  const _GoogleGPainter();

  @override
  void paint(Canvas canvas, Size size) {
    final s = size.width / 24.0;
    canvas.save();
    canvas.scale(s, s);

    final blue = Path()
      ..moveTo(23.49, 12.27)
      ..cubicTo(23.49, 11.48, 23.42, 10.73, 23.30, 10.00)
      ..lineTo(12.00, 10.00)
      ..lineTo(12.00, 14.51)
      ..lineTo(18.47, 14.51)
      ..cubicTo(18.18, 15.99, 17.33, 17.24, 16.07, 18.09)
      ..lineTo(16.07, 21.09)
      ..lineTo(19.93, 21.09)
      ..cubicTo(22.19, 19.00, 23.49, 15.92, 23.49, 12.27)
      ..close();
    canvas.drawPath(blue, Paint()..color = const Color(0xFF4285F4));

    final green = Path()
      ..moveTo(12.00, 24.00)
      ..cubicTo(15.24, 24.00, 17.95, 22.92, 19.93, 21.09)
      ..lineTo(16.07, 18.09)
      ..cubicTo(14.99, 18.81, 13.62, 19.25, 12.00, 19.25)
      ..cubicTo(8.87, 19.25, 6.22, 17.14, 5.27, 14.29)
      ..lineTo(1.29, 14.29)
      ..lineTo(1.29, 17.38)
      ..cubicTo(3.26, 21.30, 7.31, 24.00, 12.00, 24.00)
      ..close();
    canvas.drawPath(green, Paint()..color = const Color(0xFF34A853));

    final yellow = Path()
      ..moveTo(5.27, 14.29)
      ..cubicTo(5.02, 13.57, 4.89, 12.80, 4.89, 12.00)
      ..cubicTo(4.89, 11.20, 5.03, 10.43, 5.27, 9.71)
      ..lineTo(5.27, 6.62)
      ..lineTo(1.29, 6.62)
      ..cubicTo(0.47, 8.24, 0.00, 10.06, 0.00, 12.00)
      ..cubicTo(0.00, 13.94, 0.47, 15.76, 1.29, 17.38)
      ..lineTo(5.27, 14.29)
      ..close();
    canvas.drawPath(yellow, Paint()..color = const Color(0xFFFBBC05));

    final red = Path()
      ..moveTo(12.00, 4.75)
      ..cubicTo(13.77, 4.75, 15.35, 5.36, 16.60, 6.55)
      ..lineTo(20.02, 3.13)
      ..cubicTo(17.95, 1.19, 15.24, 0.00, 12.00, 0.00)
      ..cubicTo(7.31, 0.00, 3.26, 2.70, 1.29, 6.62)
      ..lineTo(5.27, 9.71)
      ..cubicTo(6.22, 6.86, 8.87, 4.75, 12.00, 4.75)
      ..close();
    canvas.drawPath(red, Paint()..color = const Color(0xFFEA4335));

    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}

/// Official 2020+ 4-color Google Drive folded-ribbon logo (87.3x78 viewBox).
class GoogleDriveLogo extends StatelessWidget {
  final double size;
  const GoogleDriveLogo({super.key, this.size = 24});

  @override
  Widget build(BuildContext context) => RepaintBoundary(
        child: CustomPaint(size: Size.square(size), painter: const _GoogleDrivePainter()),
      );
}

class _GoogleDrivePainter extends CustomPainter {
  const _GoogleDrivePainter();

  @override
  void paint(Canvas canvas, Size size) {
    const vw = 87.3;
    const vh = 78.0;
    final scale = size.width / vw;
    final dy = (size.height - vh * scale) * 0.5;
    canvas.save();
    canvas.translate(0, dy);
    canvas.scale(scale, scale);

    final darkBlue = Path()
      ..moveTo(6.6, 66.85)
      ..lineTo(10.45, 73.50)
      ..cubicTo(11.25, 74.90, 12.40, 76.00, 13.75, 76.80)
      ..lineTo(27.50, 53.00)
      ..lineTo(0.00, 53.00)
      ..cubicTo(0.00, 54.55, 0.40, 56.10, 1.20, 57.50)
      ..close();
    canvas.drawPath(darkBlue, Paint()..color = const Color(0xFF0066DA));

    final green = Path()
      ..moveTo(43.65, 25.00)
      ..lineTo(29.90, 1.20)
      ..cubicTo(28.55, 2.00, 27.40, 3.10, 26.60, 4.50)
      ..lineTo(1.20, 48.50)
      ..cubicTo(0.40, 49.90, 0.00, 51.45, 0.00, 53.00)
      ..lineTo(27.50, 53.00)
      ..close();
    canvas.drawPath(green, Paint()..color = const Color(0xFF00AC47));

    final red = Path()
      ..moveTo(73.55, 76.80)
      ..cubicTo(74.90, 76.00, 76.05, 74.90, 76.85, 73.50)
      ..lineTo(78.45, 70.75)
      ..lineTo(86.10, 57.50)
      ..cubicTo(86.90, 56.10, 87.30, 54.55, 87.30, 53.00)
      ..lineTo(59.80, 53.00)
      ..lineTo(65.65, 64.50)
      ..close();
    canvas.drawPath(red, Paint()..color = const Color(0xFFEA4335));

    final darkGreen = Path()
      ..moveTo(43.65, 25.00)
      ..lineTo(57.40, 1.20)
      ..cubicTo(56.05, 0.40, 54.50, 0.00, 52.90, 0.00)
      ..lineTo(34.40, 0.00)
      ..cubicTo(32.80, 0.00, 31.25, 0.45, 29.90, 1.20)
      ..close();
    canvas.drawPath(darkGreen, Paint()..color = const Color(0xFF00832D));

    final blue = Path()
      ..moveTo(59.80, 53.00)
      ..lineTo(27.50, 53.00)
      ..lineTo(13.75, 76.80)
      ..cubicTo(15.10, 77.60, 16.65, 78.00, 18.25, 78.00)
      ..lineTo(69.05, 78.00)
      ..cubicTo(70.65, 78.00, 72.20, 77.55, 73.55, 76.80)
      ..close();
    canvas.drawPath(blue, Paint()..color = const Color(0xFF2684FC));

    final yellow = Path()
      ..moveTo(73.40, 26.50)
      ..lineTo(60.70, 4.50)
      ..cubicTo(59.90, 3.10, 58.75, 2.00, 57.40, 1.20)
      ..lineTo(43.65, 25.00)
      ..lineTo(59.80, 53.00)
      ..lineTo(87.25, 53.00)
      ..cubicTo(87.25, 51.45, 86.85, 49.90, 86.05, 48.50)
      ..close();
    canvas.drawPath(yellow, Paint()..color = const Color(0xFFFFBA00));

    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}

/// Crisp white pill/squircle badge so multicolor Google/Drive logos pop cleanly on any glass surface.
class GoogleBrandBadge extends StatelessWidget {
  final Widget child;
  final double size;
  final bool circular;
  const GoogleBrandBadge({super.key, required this.child, this.size = 34, this.circular = false});

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    return Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        color: p.dark ? Colors.white.withAlpha(244) : Colors.white,
        shape: circular ? BoxShape.circle : BoxShape.rectangle,
        borderRadius: circular ? null : BorderRadius.circular(size * 0.28),
        border: Border.all(color: Colors.black.withAlpha(p.dark ? 26 : 16), width: 0.7),
        boxShadow: [BoxShadow(color: Colors.black.withAlpha(p.dark ? 40 : 16), blurRadius: 8, offset: const Offset(0, 2))],
      ),
      alignment: Alignment.center,
      child: child,
    );
  }
}

/// Animated iOS 27 Liquid Glass celebration dialog shown right after Google Sign-In succeeds.
Future<void> showGoogleLoginSuccessDialog(BuildContext context, {required String name, required String email, required String photoUrl, required Color accent}) {
  return showAurexDialog<void>(
    context: context,
    barrierDismissible: true,
    builder: (ctx) => _GoogleLoginSuccessCard(
      name: name,
      email: email,
      photoUrl: photoUrl,
      accent: accent,
    ),
  );
}

class _GoogleLoginSuccessCard extends StatefulWidget {
  final String name;
  final String email;
  final String photoUrl;
  final Color accent;
  const _GoogleLoginSuccessCard({required this.name, required this.email, required this.photoUrl, required this.accent});

  @override
  State<_GoogleLoginSuccessCard> createState() => _GoogleLoginSuccessCardState();
}

class _GoogleLoginSuccessCardState extends State<_GoogleLoginSuccessCard> with SingleTickerProviderStateMixin {
  late final AnimationController _ac;
  Timer? _autoClose;

  @override
  void initState() {
    super.initState();
    AurexHaptics.success();
    _ac = AnimationController(vsync: this, duration: const Duration(milliseconds: 950))..forward();
    _autoClose = Timer(const Duration(milliseconds: 2300), () {
      if (mounted) Navigator.of(context, rootNavigator: true).maybePop();
    });
  }

  @override
  void dispose() {
    _autoClose?.cancel();
    _ac.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final displayName = widget.name.isNotEmpty ? widget.name : (widget.email.isNotEmpty ? widget.email.split('@').first : 'Google Account');

    return Center(
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 28),
        child: GestureDetector(
          onTap: () => Navigator.of(context, rootNavigator: true).maybePop(),
          child: Material(
            type: MaterialType.transparency,
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: 320),
              child: GlassSurface(
                radius: kHeroRadius,
                variant: GlassVariant.liquid,
                padding: const EdgeInsets.fromLTRB(22, 26, 22, 22),
                child: Builder(builder: (_) {
                  final avatar = GoogleAccountAvatar(
                    connected: true,
                    name: widget.name,
                    email: widget.email,
                    photoUrl: widget.photoUrl,
                    size: 68,
                    showSyncDot: false,
                  );
                  final textBlock = Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(
                        'Signed in successfully',
                        style: TextStyle(color: p.textPrimary, fontSize: 18, fontWeight: FontWeight.w700, letterSpacing: -0.3),
                        textAlign: TextAlign.center,
                      ),
                      const SizedBox(height: 4),
                      Text(
                        displayName,
                        style: TextStyle(color: p.textPrimary.withAlpha(220), fontSize: 14.5, fontWeight: FontWeight.w600),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                      ),
                      if (widget.email.isNotEmpty) ...[
                        const SizedBox(height: 1),
                        Text(
                          widget.email,
                          style: TextStyle(color: p.textSecondary, fontSize: 12.5),
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                        ),
                      ],
                      const SizedBox(height: 12),
                      Container(
                        padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 5),
                        decoration: BoxDecoration(
                          color: const Color(0xFF30D158).withAlpha(p.dark ? 42 : 28),
                          borderRadius: BorderRadius.circular(99),
                          border: Border.all(color: const Color(0xFF30D158).withAlpha(80), width: 0.7),
                        ),
                        child: Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            const GoogleDriveLogo(size: 14),
                            const SizedBox(width: 6),
                            Text(
                              'Google Drive connected',
                              style: TextStyle(color: p.goodText, fontSize: 12, fontWeight: FontWeight.w600),
                            ),
                          ],
                        ),
                      ),
                    ],
                  );
                  return AnimatedBuilder(
                    animation: _ac,
                    child: textBlock,
                    builder: (context, cachedText) {
                      final t = _ac.value;
                      final ringT = Curves.easeOutCubic.transform((t / 0.55).clamp(0.0, 1.0));
                      final checkT = Curves.easeOutCubic.transform(((t - 0.25) / 0.45).clamp(0.0, 1.0));
                      final burstT = Curves.easeOutQuart.transform(((t - 0.20) / 0.65).clamp(0.0, 1.0));
                      final textT = Curves.easeOutCubic.transform(((t - 0.28) / 0.42).clamp(0.0, 1.0));
                      final movedText = Transform.translate(
                        offset: Offset(0, (1.0 - textT) * 10),
                        child: cachedText,
                      );
                      return Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          SizedBox(
                            width: 96,
                            height: 96,
                            child: Stack(
                              alignment: Alignment.center,
                              clipBehavior: Clip.none,
                              children: [
                                CustomPaint(
                                  size: const Size.square(96),
                                  painter: _LoginSuccessBurstPainter(ringProgress: ringT, burstProgress: burstT),
                                ),
                                Transform.scale(
                                  scale: 0.72 + 0.28 * Curves.easeOutBack.transform(ringT),
                                  child: avatar,
                                ),
                                Positioned(
                                  right: 8,
                                  bottom: 8,
                                  child: Transform.scale(
                                    scale: Curves.easeOutBack.transform(checkT),
                                    child: Container(
                                      width: 28,
                                      height: 28,
                                      decoration: BoxDecoration(
                                        shape: BoxShape.circle,
                                        color: const Color(0xFF30D158),
                                        border: Border.all(color: p.dark ? const Color(0xFF141824) : Colors.white, width: 2.5),
                                        boxShadow: [BoxShadow(color: const Color(0xFF30D158).withAlpha(120), blurRadius: 10)],
                                      ),
                                      child: CustomPaint(
                                        painter: _CheckStrokePainter(progress: checkT),
                                      ),
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ),
                          const SizedBox(height: 14),
                          Opacity(opacity: textT, child: movedText),
                        ],
                      );
                    },
                  );
                }),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _LoginSuccessBurstPainter extends CustomPainter {
  final double ringProgress;
  final double burstProgress;
  const _LoginSuccessBurstPainter({required this.ringProgress, required this.burstProgress});

  static const _colors = [Color(0xFF4285F4), Color(0xFF34A853), Color(0xFFFBBC05), Color(0xFFEA4335)];

  @override
  void paint(Canvas canvas, Size size) {
    final c = Offset(size.width / 2, size.height / 2);
    if (ringProgress > 0) {
      final r = 34.0 + ringProgress * 10.0;
      final alpha = ((1.0 - ringProgress * 0.55) * 140).round().clamp(0, 255);
      canvas.drawCircle(
        c,
        r,
        Paint()
          ..style = PaintingStyle.stroke
          ..strokeWidth = 2.0
          ..color = const Color(0xFF30D158).withAlpha(alpha),
      );
    }
    if (burstProgress > 0 && burstProgress < 1.0) {
      final fade = (1.0 - burstProgress).clamp(0.0, 1.0);
      for (var i = 0; i < 8; i++) {
        final ang = (i * math.pi / 4.0) - math.pi / 2.0;
        final dist = 34.0 + burstProgress * 18.0;
        final pt = Offset(c.dx + math.cos(ang) * dist, c.dy + math.sin(ang) * dist);
        final dotR = (3.2 * (1.0 - burstProgress * 0.65)).clamp(1.0, 3.2);
        canvas.drawCircle(pt, dotR, Paint()..color = _colors[i % _colors.length].withAlpha((fade * 220).round()));
      }
    }
  }

  @override
  bool shouldRepaint(covariant _LoginSuccessBurstPainter old) => old.ringProgress != ringProgress || old.burstProgress != burstProgress;
}

class _CheckStrokePainter extends CustomPainter {
  final double progress;
  const _CheckStrokePainter({required this.progress});

  @override
  void paint(Canvas canvas, Size size) {
    if (progress <= 0) return;
    final p1 = Offset(size.width * 0.27, size.height * 0.52);
    final p2 = Offset(size.width * 0.44, size.height * 0.68);
    final p3 = Offset(size.width * 0.74, size.height * 0.35);
    final path = Path()..moveTo(p1.dx, p1.dy);
    if (progress < 0.45) {
      final f = progress / 0.45;
      path.lineTo(ui.lerpDouble(p1.dx, p2.dx, f)!, ui.lerpDouble(p1.dy, p2.dy, f)!);
    } else {
      final f = ((progress - 0.45) / 0.55).clamp(0.0, 1.0);
      path.lineTo(p2.dx, p2.dy);
      path.lineTo(ui.lerpDouble(p2.dx, p3.dx, f)!, ui.lerpDouble(p2.dy, p3.dy, f)!);
    }
    canvas.drawPath(
      path,
      Paint()
        ..color = Colors.white
        ..style = PaintingStyle.stroke
        ..strokeWidth = 2.4
        ..strokeCap = StrokeCap.round
        ..strokeJoin = StrokeJoin.round,
    );
  }

  @override
  bool shouldRepaint(covariant _CheckStrokePainter old) => old.progress != progress;
}


