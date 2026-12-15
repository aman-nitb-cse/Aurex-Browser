class ExtractedTable {
  final int index;
  final String caption;
  final List<List<String>> rows;

  const ExtractedTable({
    required this.index,
    required this.caption,
    required this.rows,
  });

  int get rowCount => rows.length;
  int get colCount => rows.fold<int>(0, (m, r) => r.length > m ? r.length : m);

  String toCsv() {
    final sb = StringBuffer();
    for (final row in rows) {
      for (var i = 0; i < row.length; i++) {
        if (i > 0) sb.write(',');
        final cell = row[i];
        if (cell.contains(',') || cell.contains('"') || cell.contains('\n') || cell.contains('\r')) {
          sb.write('"${cell.replaceAll('"', '""')}"');
        } else {
          sb.write(cell);
        }
      }
      sb.writeln();
    }
    return sb.toString();
  }

  String toMarkdown() {
    if (rows.isEmpty) return '';
    final cols = colCount;
    if (cols == 0) return '';
    String clean(String s) => s.replaceAll('|', '\\|').replaceAll(RegExp(r'\s+'), ' ').trim();
    final sb = StringBuffer();
    final header = List.generate(cols, (i) => i < rows.first.length ? clean(rows.first[i]) : '');
    sb.writeln('| ${header.join(' | ')} |');
    sb.writeln('| ${List.filled(cols, '---').join(' | ')} |');
    for (var r = 1; r < rows.length; r++) {
      final line = List.generate(cols, (i) => i < rows[r].length ? clean(rows[r][i]) : '');
      sb.writeln('| ${line.join(' | ')} |');
    }
    return sb.toString();
  }
}
