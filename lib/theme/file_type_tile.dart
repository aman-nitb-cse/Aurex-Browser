import 'package:flutter/material.dart';
import 'apple_icons.dart';

class _FKind {
  final Color top;
  final Color bottom;
  final AppleIconData icon;
  final String tag;
  const _FKind(this.top, this.bottom, this.icon, [this.tag = '']);
}

_FKind _fileKindOf(String name, String kindLabel) {
  final low = name.toLowerCase();
  final dot = low.lastIndexOf('.');
  final ext = dot >= 0 && dot < low.length - 1 ? low.substring(dot + 1) : '';
  final kl = kindLabel.toUpperCase();

  const vidExts = {'mp4', 'mkv', 'webm', 'mov', 'avi', '3gp', 'm4v', 'flv', 'ts', 'wmv', 'mpg', 'mpeg', 'm3u8'};
  const audExts = {'mp3', 'm4a', 'aac', 'ogg', 'flac', 'wav', 'opus', 'wma', 'amr'};
  const imgExts = {'png', 'jpg', 'jpeg', 'gif', 'webp', 'svg', 'bmp', 'heic', 'avif', 'ico'};
  const docExts = {'doc', 'docx', 'odt', 'rtf', 'pages'};
  const txtExts = {'txt', 'md', 'log'};
  const xlsExts = {'xls', 'xlsx', 'csv', 'ods', 'numbers', 'tsv'};
  const pptExts = {'ppt', 'pptx', 'odp', 'key'};
  const arcExts = {'zip', 'rar', '7z', 'tar', 'gz', 'bz2', 'xz', 'tgz'};
  const apkExts = {'apk', 'xapk', 'apks', 'aab'};
  const binExts = {'exe', 'msi', 'dmg', 'iso', 'deb', 'pkg'};
  const bookExts = {'epub', 'mobi', 'azw3', 'azw', 'djvu', 'cbz', 'cbr'};
  const codeExts = {'html', 'htm', 'js', 'json', 'xml', 'py', 'kt', 'java', 'css', 'sh', 'sql', 'yml', 'yaml', 'dart'};
  const fontExts = {'ttf', 'otf', 'woff', 'woff2'};

  String upTag() => ext.length > 4 ? ext.substring(0, 4).toUpperCase() : ext.toUpperCase();

  if (kl == 'VIDEO' || kl == 'HLS' || vidExts.contains(ext)) {
    return _FKind(const Color(0xFFB57BFF), const Color(0xFF6E3FD8), AppleIcons.video);
  }
  if (kl == 'AUDIO' || audExts.contains(ext)) {
    return _FKind(const Color(0xFFFB5C74), const Color(0xFFFA233B), AppleIcons.musicNote);
  }
  if (imgExts.contains(ext)) {
    return _FKind(const Color(0xFF5BE585), const Color(0xFF1FA84F), AppleIcons.image);
  }
  if (ext == 'pdf') {
    return _FKind(const Color(0xFFFF6A5E), const Color(0xFFD4291D), AppleIcons.doc, 'PDF');
  }
  if (docExts.contains(ext)) {
    return _FKind(const Color(0xFF5AA9FF), const Color(0xFF1B64D6), AppleIcons.doc, 'DOC');
  }
  if (txtExts.contains(ext)) {
    return _FKind(const Color(0xFFA9AEBA), const Color(0xFF6B7180), AppleIcons.doc, 'TXT');
  }
  if (xlsExts.contains(ext)) {
    return _FKind(const Color(0xFF4BD58A), const Color(0xFF11803F), AppleIcons.sheet, upTag());
  }
  if (pptExts.contains(ext)) {
    return _FKind(const Color(0xFFFFA74A), const Color(0xFFE06A0F), AppleIcons.slides, 'PPT');
  }
  if (arcExts.contains(ext)) {
    return _FKind(const Color(0xFFFFCB4D), const Color(0xFFE0910F), AppleIcons.archive, upTag());
  }
  if (apkExts.contains(ext)) {
    return _FKind(const Color(0xFF6FE08F), const Color(0xFF21A04A), AppleIcons.android, 'APK');
  }
  if (binExts.contains(ext)) {
    return _FKind(const Color(0xFF8E94A8), const Color(0xFF4D5366), AppleIcons.installer, upTag());
  }
  if (bookExts.contains(ext)) {
    return _FKind(const Color(0xFFFFB45E), const Color(0xFFD9731A), AppleIcons.book, upTag());
  }
  if (codeExts.contains(ext)) {
    return _FKind(const Color(0xFF6C7BFF), const Color(0xFF3340C9), AppleIcons.code, upTag());
  }
  if (fontExts.contains(ext)) {
    return _FKind(const Color(0xFFB0B7C8), const Color(0xFF6A7287), AppleIcons.doc, 'FONT');
  }
  return _FKind(const Color(0xFF7DB8FF), const Color(0xFF2F7BE8), AppleIcons.doc, upTag());
}

/// Exact Flutter port of `FileTypeTile` (`QualityUi.kt` lines 109-141):
/// Soft vertical gradient squircle (`size * 0.30`), top glass gloss, white AppleIcon + bold short tag.
class FileTypeTile extends StatelessWidget {
  final String name;
  final String kindLabel;
  final double size;

  const FileTypeTile({
    super.key,
    required this.name,
    this.kindLabel = '',
    this.size = 44,
  });

  @override
  Widget build(BuildContext context) {
    final kind = _fileKindOf(name, kindLabel);
    final radius = size * 0.30;

    return Container(
      width: size,
      height: size,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(radius),
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          colors: [kind.top, kind.bottom],
        ),
      ),
      foregroundDecoration: BoxDecoration(
        borderRadius: BorderRadius.circular(radius),
        gradient: LinearGradient(
          begin: Alignment.topCenter,
          end: Alignment.bottomCenter,
          stops: const [0.0, 0.5, 1.0],
          colors: [
            Colors.white.withAlpha(82),
            Colors.white.withAlpha(10),
            Colors.transparent,
          ],
        ),
      ),
      alignment: Alignment.center,
      child: kind.tag.isEmpty
          ? AppleIcon(kind.icon, size: size * 0.50, color: Colors.white)
          : Column(
              mainAxisAlignment: MainAxisAlignment.center,
              children: [
                AppleIcon(kind.icon, size: size * 0.38, color: Colors.white),
                const SizedBox(height: 1),
                Text(
                  kind.tag,
                  style: TextStyle(
                    color: Colors.white.withAlpha(242),
                    fontSize: (size * 0.17).clamp(7.0, 12.0),
                    fontWeight: FontWeight.w900,
                    letterSpacing: 0.3,
                    height: 1.0,
                  ),
                  maxLines: 1,
                ),
              ],
            ),
    );
  }
}

AppleIconData qualityBadgeFor(String label) {
  final u = label.toUpperCase();
  if (u.contains('4K') || u.contains('2160')) return AppleIcons.quality4K;
  if (u.contains('2K') || u.contains('1440') || u.contains('1080') || u.contains('720') || u.contains('HD')) {
    return AppleIcons.highQuality;
  }
  return AppleIcons.qualitySD;
}

String qualityTierTagFor(String label) {
  final u = label.toUpperCase();
  if (u.contains('4K') || u.contains('2160')) return 'Ultra HD';
  if (u.contains('2K') || u.contains('1440')) return 'Quad HD';
  if (u.contains('1080')) return 'Full HD';
  if (u.contains('720')) return 'HD';
  if (u.contains('480') || u.contains('360') || u.contains('240')) return 'SD';
  return '';
}
