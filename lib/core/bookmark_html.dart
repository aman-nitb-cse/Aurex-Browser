import 'browser_models.dart';

class BookmarkHtmlCodec {
  static String _esc(String s) => s
      .replaceAll('&', '&amp;')
      .replaceAll('<', '&lt;')
      .replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;');

  static String _unesc(String s) => s
      .replaceAll(RegExp(r'<[^>]+>'), '')
      .replaceAll('&amp;', '&')
      .replaceAll('&lt;', '<')
      .replaceAll('&gt;', '>')
      .replaceAll('&quot;', '"')
      .replaceAll('&#39;', "'")
      .trim();

  /// Exports bookmarks + folders into standard Chrome/Firefox/Brave compatible Netscape HTML.
  static String exportHtml(List<Bookmark> bookmarks) {
    final sb = StringBuffer()
      ..writeln('<!DOCTYPE NETSCAPE-Bookmark-file-1>')
      ..writeln('<META HTTP-EQUIV="Content-Type" CONTENT="text/html; charset=UTF-8">')
      ..writeln('<TITLE>Aurex Bookmarks</TITLE>')
      ..writeln('<H1>Aurex Bookmarks</H1>')
      ..writeln('<DL><p>');

    final grouped = <String, List<Bookmark>>{};
    for (final b in bookmarks) {
      grouped.putIfAbsent(b.folder.trim(), () => []).add(b);
    }

    for (final b in grouped[''] ?? const <Bookmark>[]) {
      final sec = (b.addedAtMs > 0 ? b.addedAtMs : DateTime.now().millisecondsSinceEpoch) ~/ 1000;
      sb.writeln('    <DT><A HREF="${_esc(b.url)}" ADD_DATE="$sec">${_esc(b.title.isNotEmpty ? b.title : hostOfUrl(b.url))}</A>');
    }

    grouped.forEach((folder, items) {
      if (folder.isEmpty || items.isEmpty) return;
      sb.writeln('    <DT><H3>${_esc(folder)}</H3>');
      sb.writeln('    <DL><p>');
      for (final b in items) {
        final sec = (b.addedAtMs > 0 ? b.addedAtMs : DateTime.now().millisecondsSinceEpoch) ~/ 1000;
        sb.writeln('        <DT><A HREF="${_esc(b.url)}" ADD_DATE="$sec">${_esc(b.title.isNotEmpty ? b.title : hostOfUrl(b.url))}</A>');
      }
      sb.writeln('    </DL><p>');
    });

    sb.writeln('</DL><p>');
    return sb.toString();
  }

  /// Parses Netscape Bookmark HTML exported from Chrome, Brave, Firefox, Edge, or Aurex.
  static List<Bookmark> importHtml(String raw) {
    final out = <Bookmark>[];
    final seen = <String>{};
    final now = DateTime.now().millisecondsSinceEpoch;
    final folderStack = <String>[];
    String? pendingFolder;

    final h3Re = RegExp(r'<H3[^>]*>(.*?)</H3>', caseSensitive: false);
    final aRe = RegExp(r'<A\s+[^>]*HREF="([^"]+)"[^>]*>(.*?)</A>', caseSensitive: false);

    for (final line in raw.split('\n')) {
      final hm = h3Re.firstMatch(line);
      if (hm != null) {
        final f = _unesc(hm.group(1) ?? '');
        final low = f.toLowerCase();
        if (f.isNotEmpty && low != 'bookmarks' && low != 'bookmarks bar' && low != 'aurex bookmarks') {
          pendingFolder = f.length > 40 ? f.substring(0, 40) : f;
        }
      }
      if (line.toUpperCase().contains('<DL')) {
        folderStack.add(pendingFolder ?? '');
        pendingFolder = null;
      }
      final activeFolder = folderStack.lastWhere((e) => e.isNotEmpty, orElse: () => '');
      for (final m in aRe.allMatches(line)) {
        final u = (m.group(1) ?? '').trim();
        if (!u.startsWith('http://') && !u.startsWith('https://')) continue;
        if (!seen.add(u)) continue;
        final title = _unesc(m.group(2) ?? '');
        out.add(Bookmark(
          url: u,
          title: title.isNotEmpty ? title : hostOfUrl(u),
          folder: activeFolder,
          addedAtMs: now,
        ));
        if (out.length >= 1500) return out;
      }
      if (line.toUpperCase().contains('</DL>') && folderStack.isNotEmpty) {
        folderStack.removeLast();
      }
    }
    return out;
  }
}
