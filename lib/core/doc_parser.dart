import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

enum ParsedDocKind { pdf, docx, pptx, xlsx, csv, text }

class ParsedSlide {
  final int index;
  final String title;
  final List<String> bullets;

  const ParsedSlide({
    required this.index,
    required this.title,
    required this.bullets,
  });
}

class ParsedSheet {
  final String name;
  final List<List<String>> rows;

  const ParsedSheet({required this.name, required this.rows});
}

class ParsedDocument {
  final String fileName;
  final ParsedDocKind kind;
  final List<String> paragraphs;
  final List<ParsedSlide> slides;
  final List<ParsedSheet> sheets;
  final Uint8List rawBytes;

  const ParsedDocument({
    required this.fileName,
    required this.kind,
    required this.rawBytes,
    this.paragraphs = const [],
    this.slides = const [],
    this.sheets = const [],
  });
}

/// 100% pure-Dart offline Office & Document parser (zero native plugins, works on Android/macOS/Windows/Linux):
/// - Reads ZIP central directory using built-in `dart:io` `ZLibDecoder(raw: true)`
/// - Parses `.docx` (`word/document.xml`), `.pptx` (`ppt/slides/slide*.xml`), `.xlsx` (`sharedStrings.xml` + `sheet*.xml`),
///   `.csv`, `.txt`, `.md`, and hands `.pdf` off to native Android `PdfRenderer`.
class OfflineDocParser {
  static ParsedDocument parse(String fileName, Uint8List bytes) {
    final lower = fileName.trim().toLowerCase();
    if (lower.endsWith('.pdf')) {
      return ParsedDocument(fileName: fileName, kind: ParsedDocKind.pdf, rawBytes: bytes);
    }
    if (lower.endsWith('.docx')) {
      final zip = _readZipEntries(bytes);
      final xmlBytes = zip['word/document.xml'];
      final paras = xmlBytes != null ? _extractDocxParagraphs(utf8.decode(xmlBytes, allowMalformed: true)) : const <String>[];
      return ParsedDocument(
        fileName: fileName,
        kind: ParsedDocKind.docx,
        rawBytes: bytes,
        paragraphs: paras.isNotEmpty ? paras : const ['(Empty DOCX document)'],
      );
    }
    if (lower.endsWith('.pptx')) {
      final zip = _readZipEntries(bytes);
      final slides = _extractPptxSlides(zip);
      return ParsedDocument(
        fileName: fileName,
        kind: ParsedDocKind.pptx,
        rawBytes: bytes,
        slides: slides.isNotEmpty
            ? slides
            : const [ParsedSlide(index: 1, title: 'Presentation', bullets: ['No readable slide text found.'])],
      );
    }
    if (lower.endsWith('.xlsx')) {
      final zip = _readZipEntries(bytes);
      final sheets = _extractXlsxSheets(zip);
      return ParsedDocument(
        fileName: fileName,
        kind: ParsedDocKind.xlsx,
        rawBytes: bytes,
        sheets: sheets.isNotEmpty ? sheets : const [ParsedSheet(name: 'Sheet 1', rows: [['(Empty spreadsheet)']])],
      );
    }
    if (lower.endsWith('.csv')) {
      final text = utf8.decode(bytes, allowMalformed: true);
      final rows = _parseCsv(text);
      return ParsedDocument(
        fileName: fileName,
        kind: ParsedDocKind.csv,
        rawBytes: bytes,
        sheets: [ParsedSheet(name: fileName, rows: rows)],
      );
    }
    final text = utf8.decode(bytes, allowMalformed: true);
    final lines = text.split(RegExp(r'\r?\n'));
    return ParsedDocument(
      fileName: fileName,
      kind: ParsedDocKind.text,
      rawBytes: bytes,
      paragraphs: lines,
    );
  }

  /// Minimal RFC 1951 / PKZIP reader parsing the End-Of-Central-Directory + Central Directory records.
  static Map<String, Uint8List> _readZipEntries(Uint8List data) {
    final out = <String, Uint8List>{};
    if (data.length < 22) return out;
    final bd = ByteData.sublistView(data);

    // Find EOCD signature 0x06054b50 near the end of the archive
    var eocdOffset = -1;
    final minOff = (data.length - 65557).clamp(0, data.length - 22);
    for (var i = data.length - 22; i >= minOff; i--) {
      if (bd.getUint32(i, Endian.little) == 0x06054b50) {
        eocdOffset = i;
        break;
      }
    }
    if (eocdOffset < 0) return out;

    final totalEntries = bd.getUint16(eocdOffset + 10, Endian.little);
    var cdOff = bd.getUint32(eocdOffset + 16, Endian.little);

    for (var idx = 0; idx < totalEntries; idx++) {
      if (cdOff + 46 > data.length) break;
      if (bd.getUint32(cdOff, Endian.little) != 0x02014b50) break;

      final method = bd.getUint16(cdOff + 10, Endian.little);
      final compSize = bd.getUint32(cdOff + 20, Endian.little);
      final nameLen = bd.getUint16(cdOff + 28, Endian.little);
      final extraLen = bd.getUint16(cdOff + 30, Endian.little);
      final commentLen = bd.getUint16(cdOff + 32, Endian.little);
      final localOff = bd.getUint32(cdOff + 42, Endian.little);

      final nameStart = cdOff + 46;
      if (nameStart + nameLen > data.length) break;
      final name = utf8.decode(data.sublist(nameStart, nameStart + nameLen), allowMalformed: true);
      cdOff = nameStart + nameLen + extraLen + commentLen;

      if (name.endsWith('/') || localOff + 30 > data.length) continue;
      if (bd.getUint32(localOff, Endian.little) != 0x04034b50) continue;
      final lNameLen = bd.getUint16(localOff + 26, Endian.little);
      final lExtraLen = bd.getUint16(localOff + 28, Endian.little);
      final payloadStart = localOff + 30 + lNameLen + lExtraLen;
      if (payloadStart + compSize > data.length) continue;

      final slice = data.sublist(payloadStart, payloadStart + compSize);
      try {
        if (method == 0) {
          out[name] = slice;
        } else if (method == 8) {
          out[name] = Uint8List.fromList(ZLibDecoder(raw: true).convert(slice));
        }
      } catch (_) {}
    }
    return out;
  }

  static String _decodeXmlEntities(String s) => s
      .replaceAll('&amp;', '&')
      .replaceAll('&lt;', '<')
      .replaceAll('&gt;', '>')
      .replaceAll('&quot;', '"')
      .replaceAll('&apos;', "'")
      .replaceAll('&#xA;', '\n')
      .replaceAll('&#10;', '\n');

  static List<String> _extractDocxParagraphs(String xml) {
    final paras = <String>[];
    final pMatches = RegExp(r'<w:p\b[^>]*>([\s\S]*?)</w:p>').allMatches(xml);
    final tReg = RegExp(r'<w:t\b[^>]*>([\s\S]*?)</w:t>');
    for (final pm in pMatches) {
      final body = pm.group(1) ?? '';
      final sb = StringBuffer();
      for (final tm in tReg.allMatches(body)) {
        sb.write(_decodeXmlEntities(tm.group(1) ?? ''));
      }
      final line = sb.toString().trim();
      if (line.isNotEmpty) paras.add(line);
    }
    return paras;
  }

  static List<ParsedSlide> _extractPptxSlides(Map<String, Uint8List> zip) {
    final slideKeys = zip.keys
        .where((k) => RegExp(r'^ppt/slides/slide(\d+)\.xml$').hasMatch(k))
        .toList();
    slideKeys.sort((a, b) {
      final na = int.tryParse(RegExp(r'slide(\d+)\.xml$').firstMatch(a)?.group(1) ?? '0') ?? 0;
      final nb = int.tryParse(RegExp(r'slide(\d+)\.xml$').firstMatch(b)?.group(1) ?? '0') ?? 0;
      return na.compareTo(nb);
    });

    final pReg = RegExp(r'<a:p\b[^>]*>([\s\S]*?)</a:p>');
    final tReg = RegExp(r'<a:t\b[^>]*>([\s\S]*?)</a:t>');
    final slides = <ParsedSlide>[];

    for (var i = 0; i < slideKeys.length; i++) {
      final xml = utf8.decode(zip[slideKeys[i]]!, allowMalformed: true);
      final lines = <String>[];
      for (final pm in pReg.allMatches(xml)) {
        final sb = StringBuffer();
        for (final tm in tReg.allMatches(pm.group(1) ?? '')) {
          sb.write(_decodeXmlEntities(tm.group(1) ?? ''));
        }
        final l = sb.toString().trim();
        if (l.isNotEmpty) lines.add(l);
      }
      final title = lines.isNotEmpty ? lines.first : 'Slide ${i + 1}';
      final bullets = lines.length > 1 ? lines.sublist(1) : const <String>[];
      slides.add(ParsedSlide(index: i + 1, title: title, bullets: bullets));
    }
    return slides;
  }

  static List<ParsedSheet> _extractXlsxSheets(Map<String, Uint8List> zip) {
    // 1. Parse sharedStrings.xml
    final shared = <String>[];
    final ssBytes = zip['xl/sharedStrings.xml'];
    if (ssBytes != null) {
      final ssXml = utf8.decode(ssBytes, allowMalformed: true);
      final siReg = RegExp(r'<si\b[^>]*>([\s\S]*?)</si>');
      final tReg = RegExp(r'<t\b[^>]*>([\s\S]*?)</t>');
      for (final sm in siReg.allMatches(ssXml)) {
        final sb = StringBuffer();
        for (final tm in tReg.allMatches(sm.group(1) ?? '')) {
          sb.write(_decodeXmlEntities(tm.group(1) ?? ''));
        }
        shared.add(sb.toString());
      }
    }

    // 2. Parse workbook sheet names
    final sheetNames = <String>[];
    final wbBytes = zip['xl/workbook.xml'];
    if (wbBytes != null) {
      final wbXml = utf8.decode(wbBytes, allowMalformed: true);
      for (final m in RegExp(r'<sheet\b[^>]*name="([^"]+)"').allMatches(wbXml)) {
        sheetNames.add(_decodeXmlEntities(m.group(1) ?? 'Sheet'));
      }
    }

    final sheetKeys = zip.keys
        .where((k) => RegExp(r'^xl/worksheets/sheet(\d+)\.xml$').hasMatch(k))
        .toList();
    sheetKeys.sort((a, b) {
      final na = int.tryParse(RegExp(r'sheet(\d+)\.xml$').firstMatch(a)?.group(1) ?? '0') ?? 0;
      final nb = int.tryParse(RegExp(r'sheet(\d+)\.xml$').firstMatch(b)?.group(1) ?? '0') ?? 0;
      return na.compareTo(nb);
    });

    final rowReg = RegExp(r'<row\b[^>]*>([\s\S]*?)</row>');
    final cellReg = RegExp(r'<c\b([^>]*)>([\s\S]*?)</c>');
    final valReg = RegExp(r'<v>([\s\S]*?)</v>');
    final inlineReg = RegExp(r'<t\b[^>]*>([\s\S]*?)</t>');

    final out = <ParsedSheet>[];
    for (var i = 0; i < sheetKeys.length; i++) {
      final xml = utf8.decode(zip[sheetKeys[i]]!, allowMalformed: true);
      final rows = <List<String>>[];
      for (final rm in rowReg.allMatches(xml)) {
        final cells = <String>[];
        for (final cm in cellReg.allMatches(rm.group(1) ?? '')) {
          final attrs = cm.group(1) ?? '';
          final body = cm.group(2) ?? '';
          final isShared = attrs.contains('t="s"');
          final isInline = attrs.contains('t="inlineStr"');
          String cellVal = '';
          if (isInline) {
            cellVal = inlineReg.allMatches(body).map((m) => _decodeXmlEntities(m.group(1) ?? '')).join();
          } else {
            final vm = valReg.firstMatch(body);
            final rawV = vm?.group(1)?.trim() ?? '';
            if (isShared) {
              final idx = int.tryParse(rawV) ?? -1;
              cellVal = (idx >= 0 && idx < shared.length) ? shared[idx] : rawV;
            } else {
              cellVal = _decodeXmlEntities(rawV);
            }
          }
          cells.add(cellVal);
        }
        if (cells.any((c) => c.trim().isNotEmpty)) rows.add(cells);
        if (rows.length >= 250) break;
      }
      final name = i < sheetNames.length ? sheetNames[i] : 'Sheet ${i + 1}';
      out.add(ParsedSheet(name: name, rows: rows));
    }
    return out;
  }

  static List<List<String>> _parseCsv(String text) {
    final rows = <List<String>>[];
    var row = <String>[];
    final field = StringBuffer();
    var inQuotes = false;
    final clean = text.startsWith('\uFEFF') ? text.substring(1) : text;
    for (var i = 0; i < clean.length; i++) {
      final ch = clean[i];
      if (inQuotes) {
        if (ch == '"' && i + 1 < clean.length && clean[i + 1] == '"') {
          field.write('"');
          i++;
        } else if (ch == '"') {
          inQuotes = false;
        } else {
          field.write(ch);
        }
      } else {
        if (ch == '"') {
          inQuotes = true;
        } else if (ch == ',') {
          row.add(field.toString());
          field.clear();
        } else if (ch == '\r' || ch == '\n') {
          if (ch == '\r' && i + 1 < clean.length && clean[i + 1] == '\n') i++;
          row.add(field.toString());
          field.clear();
          if (row.any((c) => c.trim().isNotEmpty)) rows.add(row);
          row = <String>[];
        } else {
          field.write(ch);
        }
      }
    }
    if (field.isNotEmpty || row.isNotEmpty) {
      row.add(field.toString());
      if (row.any((c) => c.trim().isNotEmpty)) rows.add(row);
    }
    return rows.take(250).toList(growable: false);
  }
}
