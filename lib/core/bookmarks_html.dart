import 'package:uuid/uuid.dart';
import 'browser_models.dart';

/// Standard Netscape Bookmark HTML format (100% compatible with Chrome, Safari, Brave, Edge & Firefox).
class BookmarksHtmlCodec {
  static String _escapeHtml(String s) => s
      .replaceAll('&', '&amp;')
      .replaceAll('<', '&lt;')
      .replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;');

  static String _unescapeHtml(String s) => s
      .replaceAll('&quot;', '"')
      .replaceAll('&#39;', "'")
      .replaceAll('&apos;', "'")
      .replaceAll('&lt;', '<')
      .replaceAll('&gt;', '>')
      .replaceAll('&amp;', '&');

  static String exportHtml(List<BookmarkItem> bookmarks) {
    final byFolder = <String, List<BookmarkItem>>{};
    for (final b in bookmarks) {
      final f = b.folder.trim().isEmpty ? 'General' : b.folder.trim();
      byFolder.putIfAbsent(f, () => <BookmarkItem>[]).add(b);
    }

    final sb = StringBuffer()
      ..writeln('<!DOCTYPE NETSCAPE-Bookmark-file-1>')
      ..writeln('<META HTTP-EQUIV="Content-Type" CONTENT="text/html; charset=UTF-8">')
      ..writeln('<TITLE>Aurex Browser Bookmarks</TITLE>')
      ..writeln('<H1>Bookmarks</H1>')
      ..writeln('<DL><p>');

    for (final entry in byFolder.entries) {
      sb.writeln('    <DT><H3>${_escapeHtml(entry.key)}</H3>');
      sb.writeln('    <DL><p>');
      for (final b in entry.value) {
        final addSec = (b.createdAtMs ~/ 1000).clamp(0, 9999999999);
        sb.writeln(
          '        <DT><A HREF="${_escapeHtml(b.url)}" ADD_DATE="$addSec">${_escapeHtml(b.title.isNotEmpty ? b.title : b.host)}</A>',
        );
      }
      sb.writeln('    </DL><p>');
    }
    sb.writeln('</DL><p>');
    return sb.toString();
  }

  static List<BookmarkItem> importHtml(String html) {
    final uuid = const Uuid();
    final now = DateTime.now().millisecondsSinceEpoch;
    final out = <BookmarkItem>[];
    final folderStack = <String>['Imported'];

    final tokenReg = RegExp(
      r'(<H3[^>]*>([\s\S]*?)</H3>|<A\b([^>]*)>([\s\S]*?)</A>|</DL>)',
      caseSensitive: false,
    );
    final hrefReg = RegExp(r'HREF\s*=\s*"([^"]+)"', caseSensitive: false);

    for (final m in tokenReg.allMatches(html)) {
      final full = (m.group(0) ?? '').toUpperCase();
      if (full.startsWith('<H3')) {
        final folder = _unescapeHtml((m.group(2) ?? '').replaceAll(RegExp(r'<[^>]+>'), '').trim());
        if (folder.isNotEmpty) folderStack.add(folder);
      } else if (full.startsWith('</DL')) {
        if (folderStack.length > 1) folderStack.removeLast();
      } else if (full.startsWith('<A')) {
        final attrs = m.group(3) ?? '';
        final hrefMatch = hrefReg.firstMatch(attrs);
        final url = _unescapeHtml(hrefMatch?.group(1)?.trim() ?? '');
        if (!url.startsWith('http://') && !url.startsWith('https://')) continue;
        final title = _unescapeHtml((m.group(4) ?? '').replaceAll(RegExp(r'<[^>]+>'), '').trim());
        final host = Uri.tryParse(url)?.host.replaceFirst(RegExp(r'^www\.'), '') ?? url;
        out.add(BookmarkItem(
          id: uuid.v4(),
          title: title.isNotEmpty ? title : host,
          url: url,
          folder: folderStack.last,
          showOnStartPage: false,
          createdAtMs: now,
        ));
      }
    }
    return out;
  }
}
