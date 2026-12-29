import 'dart:math' as math;
import 'package:flutter/material.dart';
import 'aurex_theme.dart';

class AppleIconLayer {
  final String d;
  final bool fill;
  final double alpha;
  final double strokeWidth;
  final bool evenOdd;

  const AppleIconLayer.stroke(
    this.d, {
    this.alpha = 1.0,
    this.strokeWidth = 2.05,
  })  : fill = false,
        evenOdd = false;

  const AppleIconLayer.fill(
    this.d, {
    this.alpha = 1.0,
    this.evenOdd = false,
  })  : fill = true,
        strokeWidth = 0.0;
}

class AppleIconData {
  final String name;
  final List<AppleIconLayer> layers;
  final IconData? materialIcon;
  const AppleIconData(this.name, this.layers, {this.materialIcon});
  const AppleIconData.material(this.name, IconData icon)
      : materialIcon = icon,
        layers = const [];
}

/// Pure-Dart SVG Path parser supporting M/m, L/l, H/h, V/v, C/c, S/s, Q/q, A/a, Z/z.
/// Cached per path string -> 0 allocations after first paint!
/// Clears the cached parsed SVG [Path] instances during aggressive memory trim.
void clearAppleIconCache() => _SvgPathCache.clear();

class _SvgPathCache {
  static final Map<String, Path> _cache = {};
  static void clear() => _cache.clear();

  static Path parse(String d, {bool evenOdd = false}) {
    final key = evenOdd ? 'EO|$d' : d;
    final hit = _cache[key];
    if (hit != null) return hit;
    final path = _buildPath(d);
    if (evenOdd) path.fillType = PathFillType.evenOdd;
    _cache[key] = path;
    return path;
  }

  static final RegExp _tokenRe = RegExp(
    r'([MmLlHhVvCcSsQqAaZz])|([+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?)',
  );

  static Path _buildPath(String d) {
    final path = Path();
    final tokens = <String>[];
    for (final m in _tokenRe.allMatches(d)) {
      tokens.add(m.group(0)!);
    }
    var i = 0;
    var cmd = '';
    var cx = 0.0, cy = 0.0;
    var sx = 0.0, sy = 0.0;
    var prevCtrlX = 0.0, prevCtrlY = 0.0;
    var prevCmd = '';

    bool isCmd(String s) {
      if (s.length != 1) return false;
      final c = s.codeUnitAt(0);
      return c == 77 || c == 109 || c == 76 || c == 108 || c == 72 || c == 104 ||
          c == 86 || c == 118 || c == 67 || c == 99 || c == 83 || c == 115 ||
          c == 81 || c == 113 || c == 65 || c == 97 || c == 90 || c == 122;
    }
    double nextNum() => i < tokens.length ? (double.tryParse(tokens[i++]) ?? 0.0) : 0.0;

    while (i < tokens.length) {
      if (isCmd(tokens[i])) {
        cmd = tokens[i++];
        if (cmd == 'Z' || cmd == 'z') {
          path.close();
          cx = sx;
          cy = sy;
          prevCmd = cmd;
          continue;
        }
      }
      if (cmd.isEmpty) break;
      final rel = cmd == cmd.toLowerCase();
      final upper = cmd.toUpperCase();

      switch (upper) {
        case 'M':
          final x = nextNum() + (rel ? cx : 0.0);
          final y = nextNum() + (rel ? cy : 0.0);
          path.moveTo(x, y);
          cx = x;
          cy = y;
          sx = x;
          sy = y;
          cmd = rel ? 'l' : 'L';
          prevCmd = upper;
          break;
        case 'L':
          final x = nextNum() + (rel ? cx : 0.0);
          final y = nextNum() + (rel ? cy : 0.0);
          path.lineTo(x, y);
          cx = x;
          cy = y;
          prevCmd = upper;
          break;
        case 'H':
          final x = nextNum() + (rel ? cx : 0.0);
          path.lineTo(x, cy);
          cx = x;
          prevCmd = upper;
          break;
        case 'V':
          final y = nextNum() + (rel ? cy : 0.0);
          path.lineTo(cx, y);
          cy = y;
          prevCmd = upper;
          break;
        case 'C':
          final x1 = nextNum() + (rel ? cx : 0.0);
          final y1 = nextNum() + (rel ? cy : 0.0);
          final x2 = nextNum() + (rel ? cx : 0.0);
          final y2 = nextNum() + (rel ? cy : 0.0);
          final x = nextNum() + (rel ? cx : 0.0);
          final y = nextNum() + (rel ? cy : 0.0);
          path.cubicTo(x1, y1, x2, y2, x, y);
          prevCtrlX = x2;
          prevCtrlY = y2;
          cx = x;
          cy = y;
          prevCmd = upper;
          break;
        case 'S':
          final x1 = (prevCmd == 'C' || prevCmd == 'S') ? (2 * cx - prevCtrlX) : cx;
          final y1 = (prevCmd == 'C' || prevCmd == 'S') ? (2 * cy - prevCtrlY) : cy;
          final x2 = nextNum() + (rel ? cx : 0.0);
          final y2 = nextNum() + (rel ? cy : 0.0);
          final x = nextNum() + (rel ? cx : 0.0);
          final y = nextNum() + (rel ? cy : 0.0);
          path.cubicTo(x1, y1, x2, y2, x, y);
          prevCtrlX = x2;
          prevCtrlY = y2;
          cx = x;
          cy = y;
          prevCmd = upper;
          break;
        case 'Q':
          final x1 = nextNum() + (rel ? cx : 0.0);
          final y1 = nextNum() + (rel ? cy : 0.0);
          final x = nextNum() + (rel ? cx : 0.0);
          final y = nextNum() + (rel ? cy : 0.0);
          path.quadraticBezierTo(x1, y1, x, y);
          prevCtrlX = x1;
          prevCtrlY = y1;
          cx = x;
          cy = y;
          prevCmd = upper;
          break;
        case 'A':
          final rx = nextNum();
          final ry = nextNum();
          final rot = nextNum();
          final largeArc = nextNum() != 0.0;
          final sweep = nextNum() != 0.0;
          final x = nextNum() + (rel ? cx : 0.0);
          final y = nextNum() + (rel ? cy : 0.0);
          _arcTo(path, cx, cy, x, y, rx, ry, rot, largeArc, sweep);
          cx = x;
          cy = y;
          prevCmd = upper;
          break;
        default:
          i++;
      }
    }
    return path;
  }

  /// Standard W3C SVG elliptical arc to cubic Bezier segments.
  static void _arcTo(
    Path path,
    double x0,
    double y0,
    double x,
    double y,
    double rxIn,
    double ryIn,
    double xAxisRotationDeg,
    bool largeArcFlag,
    bool sweepFlag,
  ) {
    if ((x0 - x).abs() < 1e-6 && (y0 - y).abs() < 1e-6) return;
    var rx = rxIn.abs();
    var ry = ryIn.abs();
    if (rx < 1e-6 || ry < 1e-6) {
      path.lineTo(x, y);
      return;
    }

    final phi = xAxisRotationDeg * math.pi / 180.0;
    final cosPhi = math.cos(phi);
    final sinPhi = math.sin(phi);
    final dx2 = (x0 - x) / 2.0;
    final dy2 = (y0 - y) / 2.0;
    final x1p = cosPhi * dx2 + sinPhi * dy2;
    final y1p = -sinPhi * dx2 + cosPhi * dy2;

    var rxSq = rx * rx;
    var rySq = ry * ry;
    final x1pSq = x1p * x1p;
    final y1pSq = y1p * y1p;

    final lambda = x1pSq / rxSq + y1pSq / rySq;
    if (lambda > 1.0) {
      final scale = math.sqrt(lambda);
      rx *= scale;
      ry *= scale;
      rxSq = rx * rx;
      rySq = ry * ry;
    }

    final num = (rxSq * rySq - rxSq * y1pSq - rySq * x1pSq).clamp(0.0, double.infinity);
    final den = rxSq * y1pSq + rySq * x1pSq;
    final coef = (largeArcFlag == sweepFlag ? -1.0 : 1.0) * math.sqrt(den > 0 ? num / den : 0.0);
    final cxp = coef * ((rx * y1p) / ry);
    final cyp = coef * (-(ry * x1p) / rx);

    final cx = cosPhi * cxp - sinPhi * cyp + (x0 + x) / 2.0;
    final cy = sinPhi * cxp + cosPhi * cyp + (y0 + y) / 2.0;

    double angle(double ux, double uy, double vx, double vy) {
      final dot = ux * vx + uy * vy;
      final len = math.sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy));
      final ang = math.acos((len > 0 ? dot / len : 0.0).clamp(-1.0, 1.0));
      return (ux * vy - uy * vx < 0) ? -ang : ang;
    }

    final theta1 = angle(1.0, 0.0, (x1p - cxp) / rx, (y1p - cyp) / ry);
    var dTheta = angle((x1p - cxp) / rx, (y1p - cyp) / ry, (-x1p - cxp) / rx, (-y1p - cyp) / ry);
    if (!sweepFlag && dTheta > 0) dTheta -= 2.0 * math.pi;
    if (sweepFlag && dTheta < 0) dTheta += 2.0 * math.pi;

    final segs = (dTheta.abs() / (math.pi / 2.0)).ceil().clamp(1, 8);
    final delta = dTheta / segs;
    final t = (4.0 / 3.0) * math.tan(delta / 4.0);

    var a1 = theta1;
    for (var s = 0; s < segs; s++) {
      final a2 = a1 + delta;
      final sin1 = math.sin(a1), cos1 = math.cos(a1);
      final sin2 = math.sin(a2), cos2 = math.cos(a2);

      final p1x = rx * (cos1 - t * sin1);
      final p1y = ry * (sin1 + t * cos1);
      final p2x = rx * (cos2 + t * sin2);
      final p2y = ry * (sin2 - t * cos2);
      final ex = rx * cos2;
      final ey = ry * sin2;

      path.cubicTo(
        cx + cosPhi * p1x - sinPhi * p1y,
        cy + sinPhi * p1x + cosPhi * p1y,
        cx + cosPhi * p2x - sinPhi * p2y,
        cy + sinPhi * p2x + cosPhi * p2y,
        cx + cosPhi * ex - sinPhi * ey,
        cy + sinPhi * ex + cosPhi * ey,
      );
      a1 = a2;
    }
  }
}

/// Renders any [AppleIconData] identically to Kotlin `AppleIcons.kt` (24-unit grid, round caps/joins).
class AppleIcon extends StatelessWidget {
  final AppleIconData icon;
  final double size;
  final Color? color;
  final double? strokeScale;

  const AppleIcon(
    this.icon, {
    super.key,
    this.size = 20,
    this.color,
    this.strokeScale,
  });

  @override
  Widget build(BuildContext context) {
    final tint = color ?? AurexPalette.of(context).textPrimary;
    if (icon.materialIcon != null) {
      return Icon(icon.materialIcon!, size: size, color: tint);
    }
    return SizedBox(
      width: size,
      height: size,
      child: CustomPaint(
        painter: _AppleIconPainter(icon, tint, strokeScale ?? 1.0),
      ),
    );
  }
}

class _AppleIconPainter extends CustomPainter {
  final AppleIconData icon;
  final Color color;
  final double strokeScale;

  const _AppleIconPainter(this.icon, this.color, this.strokeScale);

  @override
  void paint(Canvas canvas, Size size) {
    final sx = size.width / 24.0;
    final sy = size.height / 24.0;
    canvas.save();
    canvas.scale(sx, sy);

    for (final layer in icon.layers) {
      final path = _SvgPathCache.parse(layer.d, evenOdd: layer.evenOdd);
      final paint = Paint()
        ..color = color.withAlpha((color.a * layer.alpha * 255).round().clamp(0, 255))
        ..isAntiAlias = true;
      if (layer.fill) {
        paint.style = PaintingStyle.fill;
      } else {
        paint
          ..style = PaintingStyle.stroke
          ..strokeWidth = layer.strokeWidth * strokeScale
          ..strokeCap = StrokeCap.round
          ..strokeJoin = StrokeJoin.round;
      }
      canvas.drawPath(path, paint);
    }

    canvas.restore();
  }

  @override
  bool shouldRepaint(covariant _AppleIconPainter old) =>
      old.icon.name != icon.name || old.color != color || old.strokeScale != strokeScale;
}

String _circ(double cx, double cy, double r) =>
    'M${cx - r},$cy a$r,$r 0 1,0 ${2 * r},0 a$r,$r 0 1,0 ${-2 * r},0z';

String _rr(double x, double y, double w, double h, double r) =>
    'M${x + r},$y h${w - 2 * r} a$r,$r 0 0 1 $r,$r v${h - 2 * r} a$r,$r 0 0 1 ${-r},$r '
    'h${-(w - 2 * r)} a$r,$r 0 0 1 ${-r},${-r} v${-(h - 2 * r)} a$r,$r 0 0 1 $r,${-r}z';

/// Unified Aurex Vault Material Rounded icon catalog (`Icons.*_rounded`) with custom SVG fallbacks
/// only for browser-exclusive glyphs (`incognito`, rotation hints, 4K/SD, DOM selector arrows).
class AppleIcons {
  static const download = AppleIconData.material('Download', Icons.download_rounded);
  static const refresh = AppleIconData.material('Refresh', Icons.refresh_rounded);
  static const visibility = AppleIconData.material('Visibility', Icons.visibility_rounded);
  static const visibilityOff = AppleIconData.material('VisibilityOff', Icons.visibility_off_rounded);
  static const shield = AppleIconData.material('Shield', Icons.shield_rounded);
  static const security = AppleIconData.material('Security', Icons.verified_user_rounded);
  static const movie = AppleIconData.material('Movie', Icons.movie_rounded);
  static const search = AppleIconData.material('Search', Icons.search_rounded);
  static const delete = AppleIconData.material('Delete', Icons.delete_outline_rounded);
  static const deleteSweep = AppleIconData.material('DeleteSweep', Icons.delete_sweep_rounded);
  static const copy = AppleIconData.material('Copy', Icons.content_copy_rounded);
  static const playCircle = AppleIconData.material('PlayCircle', Icons.play_circle_rounded);
  static const playArrow = AppleIconData.material('PlayArrow', Icons.play_arrow_rounded);
  static const pause = AppleIconData.material('Pause', Icons.pause_rounded);
  static const replay = AppleIconData.material('Replay', Icons.replay_rounded);
  static const pictureInPictureAlt = AppleIconData.material('Pip', Icons.picture_in_picture_alt_rounded);
  static const moreVert = AppleIconData.material('Ellipsis', Icons.more_horiz_rounded);
  static const close = AppleIconData.material('Close', Icons.close_rounded);
  static const bolt = AppleIconData.material('Bolt', Icons.bolt_rounded);
  static const share = AppleIconData.material('Share', Icons.ios_share_rounded);
  static const musicNote = AppleIconData.material('MusicNote', Icons.music_note_rounded);
  static const audiotrack = AppleIconData.material('Speaker', Icons.volume_up_rounded);
  static const headphones = AppleIconData.material('Headphones', Icons.headphones_rounded);
  static const add = AppleIconData.material('Add', Icons.add_rounded);
  static const remove = AppleIconData.material('Remove', Icons.remove_rounded);
  static const settings = AppleIconData.material('Gear', Icons.settings_rounded);
  static const history = AppleIconData.material('History', Icons.history_rounded);
  static const star = AppleIconData.material('StarFill', Icons.star_rounded);
  static const info = AppleIconData.material('Info', Icons.info_outline_rounded);
  static const errorOutline = AppleIconData.material('Exclaim', Icons.warning_amber_rounded);
  static const desktopWindows = AppleIconData.material('Desktop', Icons.desktop_windows_rounded);
  static const darkMode = AppleIconData.material('Moon', Icons.dark_mode_rounded);
  static const bedtime = AppleIconData.material('Sleep', Icons.snooze_rounded);
  static const nightMode = AppleIconData.material('NightMode', Icons.nights_stay_rounded);
  static const contrast = AppleIconData.material('Contrast', Icons.contrast_rounded);
  static const check = AppleIconData.material('Check', Icons.check_rounded);
  static const article = AppleIconData('Article', [
    AppleIconLayer.stroke('M7.3,3 h9.4 a2.8,2.8 0 0 1 2.8,2.8 v12.4 a2.8,2.8 0 0 1 -2.8,2.8 h-9.4 a2.8,2.8 0 0 1 -2.8,-2.8 v-12.4 a2.8,2.8 0 0 1 2.8,-2.8z', strokeWidth: 2.05),
    AppleIconLayer.stroke('M8.5 8.5h7M8.5 12h7M8.5 15.5h4', strokeWidth: 2.05),
  ]);
  static const arrowBack = AppleIconData.material('ChevronLeft', Icons.chevron_left_rounded);
  static const arrowForward = AppleIconData.material('ChevronRight', Icons.chevron_right_rounded);
  static const chevronRight = arrowForward;
  static const speed = AppleIconData.material('Gauge', Icons.speed_rounded);
  static const palette = AppleIconData.material('Palette', Icons.palette_rounded);
  static const sparkles = AppleIconData.material('Sparkles', Icons.auto_awesome_rounded);
  static const tune = AppleIconData.material('Tune', Icons.tune_rounded);
  static const language = AppleIconData.material('Globe', Icons.public_rounded);
  static const home = AppleIconData.material('House', Icons.home_rounded);
  static final rotateToPortrait = AppleIconData('RotatePortrait', [
    const AppleIconLayer.stroke('M11.0 13.5H6.3a2 2 0 0 0-2 2v2.5a2 2 0 0 0 2 2h6.7a2 2 0 0 0 2-2v-0.6', alpha: 0.50, strokeWidth: 2.0),
    const AppleIconLayer.stroke('M6.2 10.8A4.6 4.6 0 0 1 10.2 6.4', strokeWidth: 2.0),
    const AppleIconLayer.stroke('M8.3 4.7L10.4 6.4L8.5 8.5', strokeWidth: 2.0),
    AppleIconLayer.fill('${_rr(12.8, 4.0, 6.9, 11.0, 2.1)} ${_circ(16.25, 6.2, 0.95)}', evenOdd: true),
  ]);
  static final rotateToLandscape = AppleIconData('RotateLandscape', [
    const AppleIconLayer.stroke('M7.4 15.0H6.0a2 2 0 0 1-2-2V6.3a2 2 0 0 1 2-2h2.5a2 2 0 0 1 2 2v4.9', alpha: 0.50, strokeWidth: 2.0),
    const AppleIconLayer.stroke('M13.2 6.2A4.6 4.6 0 0 1 17.6 10.2', strokeWidth: 2.0),
    const AppleIconLayer.stroke('M15.5 8.5L17.6 10.4L19.3 8.3', strokeWidth: 2.0),
    AppleIconLayer.fill('${_rr(9.0, 12.8, 11.0, 6.9, 2.1)} ${_circ(11.2, 16.25, 0.95)}', evenOdd: true),
  ]);
  static const repeat = AppleIconData.material('Repeat', Icons.repeat_rounded);
  static const lock = AppleIconData.material('Lock', Icons.lock_rounded);
  static const image = AppleIconData.material('Photo', Icons.image_rounded);
  static const highQuality = AppleIconData.material('HD', Icons.hd_rounded);
  static final quality4K = AppleIconData('Quality4K', [
    AppleIconLayer.stroke(_rr(3, 5, 18, 14, 3), strokeWidth: 2.1),
    const AppleIconLayer.stroke('M7.5 9.5v3h3M10.5 9.5v5', strokeWidth: 2.1),
    const AppleIconLayer.stroke('M14 9.5v5M17.5 9.5L14.5 12l3 2.5', strokeWidth: 2.1),
  ]);
  static final qualitySD = AppleIconData('QualitySD', [
    AppleIconLayer.stroke(_rr(3, 5, 18, 14, 3), strokeWidth: 2.1),
    const AppleIconLayer.stroke('M10.3 10.4C9.4 9.3 6.9 9.6 7 11c.1 1.3 3.2.9 3.2 2.5 0 1.5-2.7 1.6-3.4.4', strokeWidth: 2.1),
    const AppleIconLayer.stroke('M13 9.5h1.4a2.5 2.5 0 0 1 0 5H13z', strokeWidth: 2.1),
  ]);
  static const fullscreen = AppleIconData.material('Fullscreen', Icons.fullscreen_rounded);
  static const folderZip = AppleIconData.material('Folder', Icons.folder_rounded);
  static const closedCaption = AppleIconData.material('Caption', Icons.closed_caption_rounded);
  static const bookmark = AppleIconData.material('Bookmark', Icons.bookmark_border_rounded);
  static const bookmarkFilled = AppleIconData.material('BookmarkFill', Icons.bookmark_rounded);
  static final incognito = AppleIconData('Incognito', [
    const AppleIconLayer.stroke('M3 11.5h18', strokeWidth: 2.2),
    const AppleIconLayer.stroke('M5.4 11.5l1.7-5.2a1.6 1.6 0 0 1 1.5-1.1h6.8a1.6 1.6 0 0 1 1.5 1.1l1.7 5.2', strokeWidth: 2.2),
    AppleIconLayer.stroke(_circ(8, 16.6, 2.8), strokeWidth: 2.2),
    AppleIconLayer.stroke(_circ(16, 16.6, 2.8), strokeWidth: 2.2),
    const AppleIconLayer.stroke('M10.8 16.2a2.4 2.4 0 0 1 2.4 0', strokeWidth: 2.2),
  ]);
  static const cookie = AppleIconData.material('Cookie', Icons.cookie_rounded);
  static const screenshot = AppleIconData.material('Screenshot', Icons.screenshot_rounded);
  static const tabs = AppleIconData('Tabs', [
    AppleIconLayer.stroke('M6,7.5 h12 a3,3 0 0 1 3,3 v6.5 a3,3 0 0 1 -3,3 h-12 a3,3 0 0 1 -3,-3 v-6.5 a3,3 0 0 1 3,-3z', strokeWidth: 2.05),
    AppleIconLayer.stroke('M6.5 4h11', strokeWidth: 2.05),
  ]);
  static const toolbarBar = AppleIconData.material('ToolbarBar', Icons.view_day_rounded);
  static const swipe = AppleIconData.material('Swipe', Icons.swipe_rounded);
  static const installer = AppleIconData.material('Disc', Icons.album_rounded);
  static const fitScreen = AppleIconData.material('FitScreen', Icons.fit_screen_rounded);
  static const autoScroll = AppleIconData.material('AutoScroll', Icons.keyboard_double_arrow_down_rounded);
  static const crop = AppleIconData.material('Crop', Icons.crop_rounded);
  static const android = AppleIconData.material('Package', Icons.inventory_2_rounded);
  static const video = AppleIconData.material('Video', Icons.ondemand_video_rounded);
  static const doc = AppleIconData.material('Doc', Icons.description_rounded);
  static const sheet = AppleIconData.material('Sheet', Icons.table_chart_rounded);
  static const slides = AppleIconData.material('Slides', Icons.slideshow_rounded);
  static const archive = AppleIconData.material('Archive', Icons.folder_zip_rounded);
  static const code = AppleIconData.material('Code', Icons.code_rounded);
  static const book = AppleIconData.material('Book', Icons.menu_book_rounded);
  static const dragHandle = AppleIconData.material('DragHandle', Icons.drag_handle_rounded);
  static const chevronUp = AppleIconData.material('ChevronUp', Icons.keyboard_arrow_up_rounded);
  static const chevronDown = AppleIconData.material('ChevronDown', Icons.keyboard_arrow_down_rounded);
  static const swapVert = AppleIconData.material('SwapVert', Icons.swap_vert_rounded);
  static const skipPrevious = AppleIconData.material('SkipPrevious', Icons.skip_previous_rounded);
  static const skipNext = AppleIconData.material('SkipNext', Icons.skip_next_rounded);
  static const shuffle = AppleIconData.material('Shuffle', Icons.shuffle_rounded);
  static const queueMusic = AppleIconData.material('QueueMusic', Icons.queue_music_rounded);
  static const link = AppleIconData.material('Link', Icons.link_rounded);
  static const addHome = AppleIconData.material('AddHome', Icons.add_box_rounded);
  static const edit = AppleIconData.material('Edit', Icons.edit_rounded);
  static const favorite = AppleIconData.material('Favorite', Icons.favorite_rounded);
  static const favoriteBorder = AppleIconData.material('FavoriteBorder', Icons.favorite_border_rounded);
  static const arrowUpLeft = AppleIconData.material('ArrowUpLeft', Icons.north_west_rounded);
  static const openInBrowser = AppleIconData.material('OpenInBrowser', Icons.open_in_new_rounded);
  static const cloud = AppleIconData.material('Cloud', Icons.cloud_rounded);
  static const cloudDownload = AppleIconData.material('CloudDownload', Icons.cloud_download_rounded);
  static const splitScreen = AppleIconData.material('SplitScreen', Icons.splitscreen_rounded);
  static const user = AppleIconData.material('User', Icons.person_rounded);
  static const logout = AppleIconData.material('Logout', Icons.logout_rounded);
  static final dynamicIsland = AppleIconData('DynamicIsland', [
    const AppleIconLayer.stroke('M6.5 8.5 H17.5 C19.43 8.5 21 10.07 21 12 C21 13.93 19.43 15.5 17.5 15.5 H6.5 C4.57 15.5 3 13.93 3 12 C3 10.07 4.57 8.5 6.5 8.5 Z', strokeWidth: 2.0),
    const AppleIconLayer.fill('M16.2 10.7 A1.3 1.3 0 1 0 16.2 13.3 A1.3 1.3 0 1 0 16.2 10.7 Z'),
  ]);
  static const findInPage = AppleIconData.material('FindInPage', Icons.find_in_page_rounded);
  static const extension = AppleIconData.material('Extension', Icons.extension_rounded);
  static const print = AppleIconData.material('Print', Icons.print_rounded);
  static const readAloud = AppleIconData.material('ReadAloud', Icons.record_voice_over_rounded);
  static const pin = AppleIconData.material('Pin', Icons.push_pin_rounded);
  static const textFields = AppleIconData.material('TextFields', Icons.text_fields_rounded);
  static const vibration = AppleIconData.material('Vibration', Icons.vibration_rounded);
  static const equalizer = AppleIconData.material('Equalizer', Icons.graphic_eq_rounded);
  static const undo = AppleIconData.material('Undo', Icons.undo_rounded);
  static const redo = AppleIconData.material('Redo', Icons.redo_rounded);
  static const camera = AppleIconData.material('Camera', Icons.videocam_rounded);
  static const mic = AppleIconData.material('Mic', Icons.mic_rounded);
  static const location = AppleIconData.material('Location', Icons.location_on_rounded);
  static const notifications = AppleIconData.material('Notifications', Icons.notifications_rounded);
  static const sun = AppleIconData.material('Sun', Icons.wb_sunny_rounded);
  static const seekBack10 = AppleIconData.material('SeekBack10', Icons.replay_10_rounded);
  static const seekFwd10 = AppleIconData.material('SeekFwd10', Icons.forward_10_rounded);
  static const lockOpen = AppleIconData.material('LockOpen', Icons.lock_open_rounded);
  static final selectParent = AppleIconData('SelectParent', [
    const AppleIconLayer.stroke('M14 10L19.5 4.5', strokeWidth: 2.15),
    const AppleIconLayer.stroke('M14.5 4.5h5v5', strokeWidth: 2.15),
    const AppleIconLayer.stroke('M10 14L4.5 19.5', strokeWidth: 2.15),
    const AppleIconLayer.stroke('M9.5 19.5h-5v-5', strokeWidth: 2.15),
  ]);
  static final selectChild = AppleIconData('SelectChild', [
    const AppleIconLayer.stroke('M19.5 4.5L14 10', strokeWidth: 2.15),
    const AppleIconLayer.stroke('M14 5.2v4.8h4.8', strokeWidth: 2.15),
    const AppleIconLayer.stroke('M4.5 19.5L10 14', strokeWidth: 2.15),
    const AppleIconLayer.stroke('M10 18.8V14H5.2', strokeWidth: 2.15),
  ]);
}

// ── Exact Safari Glyphs & Signature Toolbar Controls (Port of `Icons.kt`) ────

enum SafariGlyphKind {
  back,
  forward,
  tabs,
  download,
  more,
  home,
  lock,
  search,
  close,
  share,
  bookmark,
}

class SafariGlyph extends StatelessWidget {
  final SafariGlyphKind glyph;
  final double size;
  final Color? tint;
  final double strokeWidth;

  const SafariGlyph(
    this.glyph, {
    super.key,
    this.size = 22,
    this.tint,
    this.strokeWidth = 2.15,
  });

  @override
  Widget build(BuildContext context) {
    final c = tint ?? AurexPalette.of(context).textPrimary;
    return SizedBox(
      width: size,
      height: size,
      child: CustomPaint(painter: _SafariGlyphPainter(glyph, c, strokeWidth)),
    );
  }
}

class _SafariGlyphPainter extends CustomPainter {
  final SafariGlyphKind glyph;
  final Color tint;
  final double strokeWidth;

  const _SafariGlyphPainter(this.glyph, this.tint, this.strokeWidth);

  @override
  void paint(Canvas canvas, Size size) {
    final s = math.min(size.width, size.height);
    final stroke = Paint()
      ..color = tint
      ..style = PaintingStyle.stroke
      ..strokeWidth = strokeWidth
      ..strokeCap = StrokeCap.round
      ..strokeJoin = StrokeJoin.round;

    Path poly(List<double> coords) {
      final p = Path();
      for (var i = 0; i + 1 < coords.length; i += 2) {
        if (i == 0) {
          p.moveTo(coords[i] * s, coords[i + 1] * s);
        } else {
          p.lineTo(coords[i] * s, coords[i + 1] * s);
        }
      }
      return p;
    }

    switch (glyph) {
      case SafariGlyphKind.back:
        canvas.drawPath(poly([0.63, 0.20, 0.36, 0.50, 0.63, 0.80]), stroke);
        break;
      case SafariGlyphKind.forward:
        canvas.drawPath(poly([0.37, 0.20, 0.64, 0.50, 0.37, 0.80]), stroke);
        break;
      case SafariGlyphKind.tabs:
        canvas.drawRRect(
          RRect.fromRectAndRadius(Rect.fromLTWH(0.11 * s, 0.20 * s, 0.78 * s, 0.60 * s), Radius.circular(0.15 * s)),
          stroke,
        );
        break;
      case SafariGlyphKind.download:
        canvas.drawPath(poly([0.50, 0.15, 0.50, 0.61]), stroke);
        canvas.drawPath(poly([0.34, 0.46, 0.50, 0.63, 0.66, 0.46]), stroke);
        canvas.drawPath(poly([0.20, 0.72, 0.20, 0.82, 0.80, 0.82, 0.80, 0.72]), stroke);
        break;
      case SafariGlyphKind.more:
        final fill = Paint()..color = tint..style = PaintingStyle.fill;
        final r = 0.065 * s;
        canvas.drawCircle(Offset(0.24 * s, 0.50 * s), r, fill);
        canvas.drawCircle(Offset(0.50 * s, 0.50 * s), r, fill);
        canvas.drawCircle(Offset(0.76 * s, 0.50 * s), r, fill);
        break;
      case SafariGlyphKind.home:
        canvas.drawPath(poly([0.18, 0.48, 0.50, 0.18, 0.82, 0.48]), stroke);
        canvas.drawPath(poly([0.27, 0.44, 0.27, 0.82, 0.73, 0.82, 0.73, 0.44]), stroke);
        break;
      case SafariGlyphKind.lock:
        canvas.drawRRect(
          RRect.fromRectAndRadius(Rect.fromLTWH(0.24 * s, 0.44 * s, 0.52 * s, 0.38 * s), Radius.circular(0.10 * s)),
          stroke,
        );
        canvas.drawArc(
          Rect.fromLTWH(0.32 * s, 0.16 * s, 0.36 * s, 0.38 * s),
          math.pi,
          math.pi,
          false,
          stroke,
        );
        break;
      case SafariGlyphKind.search:
        canvas.drawCircle(Offset(0.44 * s, 0.44 * s), 0.24 * s, stroke);
        canvas.drawPath(poly([0.62, 0.62, 0.82, 0.82]), stroke);
        break;
      case SafariGlyphKind.close:
        canvas.drawPath(poly([0.28, 0.28, 0.72, 0.72]), stroke);
        canvas.drawPath(poly([0.72, 0.28, 0.28, 0.72]), stroke);
        break;
      case SafariGlyphKind.share:
        canvas.drawPath(poly([0.50, 0.72, 0.50, 0.20]), stroke);
        canvas.drawPath(poly([0.34, 0.35, 0.50, 0.19, 0.66, 0.35]), stroke);
        canvas.drawPath(poly([0.24, 0.46, 0.24, 0.82, 0.76, 0.82, 0.76, 0.46]), stroke);
        break;
      case SafariGlyphKind.bookmark:
        canvas.drawPath(poly([0.30, 0.16, 0.70, 0.16, 0.70, 0.84, 0.50, 0.66, 0.30, 0.84, 0.30, 0.16]), stroke);
        break;
    }
  }

  @override
  bool shouldRepaint(covariant _SafariGlyphPainter old) =>
      old.glyph != glyph || old.tint != tint || old.strokeWidth != strokeWidth;
}

/// Exact Kotlin `TabCounterButton`: circular glass tile holding a rounded-rect border with the live count inside.
class TabCounterButton extends StatelessWidget {
  final int count;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;
  final double size;
  final Color? tint;

  const TabCounterButton({
    super.key,
    required this.count,
    required this.onTap,
    this.onLongPress,
    this.size = 38,
    this.tint,
  });

  @override
  Widget build(BuildContext context) {
    final fg = tint ?? AurexPalette.of(context).textPrimary;
    final boxSide = size * 0.54;
    return Semantics(
      button: true,
      label: 'Tabs, $count open',
      child: GlowPress(
        onTap: onTap,
        onLongPress: onLongPress,
        radius: size / 2,
        child: GlassSurface(
          radius: size / 2,
          variant: GlassVariant.tile,
          useBlur: false,
          child: SizedBox(
            width: size,
            height: size,
            child: Center(
              child: Stack(
                alignment: Alignment.center,
                children: [
                  SizedBox(
                    width: boxSide,
                    height: boxSide,
                    child: CustomPaint(
                      painter: _TabRectPainter(fg, size < 34 ? 1.85 : 2.05),
                    ),
                  ),
                  Text(
                    count > 99 ? '99+' : '$count',
                    style: TextStyle(
                      color: fg,
                      fontSize: count > 9 ? size * 0.21 : size * 0.24,
                      fontWeight: FontWeight.w700,
                      height: 1.0,
                    ),
                    maxLines: 1,
                  ),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _TabRectPainter extends CustomPainter {
  final Color color;
  final double strokeWidth;
  const _TabRectPainter(this.color, this.strokeWidth);

  @override
  void paint(Canvas canvas, Size size) {
    final s = size.shortestSide;
    canvas.drawRRect(
      RRect.fromRectAndRadius(
        Rect.fromLTWH(0.06 * s, 0.13 * s, 0.88 * s, 0.74 * s),
        Radius.circular(0.20 * s),
      ),
      Paint()
        ..color = color
        ..style = PaintingStyle.stroke
        ..strokeWidth = strokeWidth
        ..strokeCap = StrokeCap.round
        ..strokeJoin = StrokeJoin.round,
    );
  }

  @override
  bool shouldRepaint(covariant _TabRectPainter old) =>
      old.color != color || old.strokeWidth != strokeWidth;
}

/// Exact Kotlin `MenuDotsButton` (iOS 27 glossy accent bubble with 3 horizontal white dots + specular rim + colored glow).
class MenuDotsButton extends StatelessWidget {
  final VoidCallback onTap;
  final VoidCallback? onLongPress;
  final Color accent;
  final double size;

  const MenuDotsButton({
    super.key,
    required this.onTap,
    this.onLongPress,
    required this.accent,
    this.size = 36,
  });

  @override
  Widget build(BuildContext context) {
    return Semantics(
      button: true,
      label: 'Menu',
      child: GlowPress(
        onTap: onTap,
        onLongPress: onLongPress,
        radius: size / 2,
        swell: true,
        child: GlassSurface(
          radius: size / 2,
          variant: GlassVariant.tinted,
          tint: accent,
          useBlur: false,
          child: SizedBox(
            width: size,
            height: size,
            child: Center(
              child: SizedBox(
                width: size * 0.52,
                height: size * 0.52,
                child: CustomPaint(painter: _MenuDotsPainter()),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _MenuDotsPainter extends CustomPainter {
  @override
  void paint(Canvas canvas, Size size) {
    final s = size.shortestSide;
    final r = 0.095 * s;
    final p = Paint()..color = Colors.white..style = PaintingStyle.fill;
    canvas.drawCircle(Offset(0.20 * s, 0.50 * s), r, p);
    canvas.drawCircle(Offset(0.50 * s, 0.50 * s), r, p);
    canvas.drawCircle(Offset(0.80 * s, 0.50 * s), r, p);
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}

/// Exact Flutter port of Kotlin `Icons.kt` `SafariButton`.
class SafariButton extends StatelessWidget {
  final SafariGlyphKind glyph;
  final String contentDescription;
  final VoidCallback onTap;
  final VoidCallback? onLongPress;
  final double size;
  final double glyphSize;
  final bool enabled;
  final bool accent;
  final String? badge;
  final Color? tint;

  const SafariButton({
    super.key,
    required this.glyph,
    required this.contentDescription,
    required this.onTap,
    this.onLongPress,
    this.size = 42.0,
    this.glyphSize = 20.0,
    this.enabled = true,
    this.accent = false,
    this.badge,
    this.tint,
  });

  @override
  Widget build(BuildContext context) {
    final p = AurexPalette.of(context);
    final scope = AurexGlassScope.of(context);
    final fg = accent ? Colors.white : (tint ?? p.textPrimary);

    return Semantics(
      button: true,
      enabled: enabled,
      label: contentDescription,
      child: SizedBox(
        width: size,
        height: size,
        child: Stack(
          alignment: Alignment.center,
          clipBehavior: Clip.none,
          children: [
            GlowPress(
              onTap: onTap,
              onLongPress: onLongPress,
              radius: size / 2,
              enabled: enabled,
              swell: accent,
              child: GlassSurface(
                radius: size / 2,
                variant: accent ? GlassVariant.tinted : GlassVariant.tile,
                tint: accent ? scope.accent : null,
                useBlur: false,
                child: SizedBox(
                  width: size,
                  height: size,
                  child: Center(
                    child: SafariGlyph(glyph, size: glyphSize, tint: fg),
                  ),
                ),
              ),
            ),
            if (badge != null && badge!.isNotEmpty)
              Positioned(
                top: -2,
                right: -2,
                child: Container(
                  constraints: const BoxConstraints(minWidth: 16, minHeight: 16),
                  padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 1),
                  decoration: BoxDecoration(
                    color: scope.accent,
                    borderRadius: BorderRadius.circular(8),
                  ),
                  alignment: Alignment.center,
                  child: Text(
                    badge!,
                    style: const TextStyle(
                      color: Colors.white,
                      fontSize: 10,
                      fontWeight: FontWeight.w700,
                      height: 1.0,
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
