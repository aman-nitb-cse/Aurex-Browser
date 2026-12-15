import 'dart:convert';
import 'dart:typed_data';
import 'package:flutter/material.dart';

class _QrSpec {
  final int ver;
  final int ecPerBlock;
  final int b1;
  final int d1;
  final int b2;
  final int d2;
  final List<int> aligns;

  const _QrSpec(this.ver, this.ecPerBlock, this.b1, this.d1, this.b2, this.d2, this.aligns);
  int get dataCap => b1 * d1 + b2 * d2;
}

/// Pure-Dart ISO/IEC 18004 QR Code Encoder (Byte Mode, Error Correction Level L, Versions 1..10).
/// Supports up to 268 UTF-8 bytes with zero external packages — razor-sharp on every platform.
class AurexQrEncoder {
  static const List<_QrSpec> _specs = [
    _QrSpec(1, 7, 1, 19, 0, 0, []),
    _QrSpec(2, 10, 1, 34, 0, 0, [6, 18]),
    _QrSpec(3, 15, 1, 55, 0, 0, [6, 22]),
    _QrSpec(4, 20, 1, 80, 0, 0, [6, 26]),
    _QrSpec(5, 26, 1, 108, 0, 0, [6, 30]),
    _QrSpec(6, 18, 2, 68, 0, 0, [6, 34]),
    _QrSpec(7, 20, 2, 78, 0, 0, [6, 22, 38]),
    _QrSpec(8, 24, 2, 97, 0, 0, [6, 24, 42]),
    _QrSpec(9, 30, 2, 116, 0, 0, [6, 26, 46]),
    _QrSpec(10, 18, 2, 68, 2, 69, [6, 28, 50]),
  ];

  static final List<int> _gfExp = _buildGfExp();
  static final List<int> _gfLog = _buildGfLog();

  static List<int> _buildGfExp() {
    final exp = List<int>.filled(512, 0);
    var x = 1;
    for (var i = 0; i < 255; i++) {
      exp[i] = x;
      x <<= 1;
      if ((x & 0x100) != 0) x ^= 0x11D;
    }
    for (var i = 255; i < 512; i++) {
      exp[i] = exp[i - 255];
    }
    return exp;
  }

  static List<int> _buildGfLog() {
    final log = List<int>.filled(256, 0);
    var x = 1;
    for (var i = 0; i < 255; i++) {
      log[x] = i;
      x <<= 1;
      if ((x & 0x100) != 0) x ^= 0x11D;
    }
    return log;
  }

  static int _gfMul(int a, int b) => (a == 0 || b == 0) ? 0 : _gfExp[_gfLog[a] + _gfLog[b]];

  static List<int> _rsEncode(List<int> data, int ecLen) {
    var poly = <int>[1];
    for (var i = 0; i < ecLen; i++) {
      final nxt = List<int>.filled(poly.length + 1, 0);
      final root = _gfExp[i];
      for (var j = 0; j < poly.length; j++) {
        nxt[j] ^= poly[j];
        nxt[j + 1] ^= _gfMul(poly[j], root);
      }
      poly = nxt;
    }
    final rem = List<int>.filled(data.length + ecLen, 0);
    for (var i = 0; i < data.length; i++) {
      rem[i] = data[i];
    }
    for (var i = 0; i < data.length; i++) {
      final coef = rem[i];
      if (coef != 0) {
        for (var j = 1; j < poly.length; j++) {
          rem[i + j] ^= _gfMul(poly[j], coef);
        }
      }
    }
    return rem.sublist(data.length);
  }

  static int _bchFormat(int ecBits, int mask) {
    final data = (ecBits << 3) | mask;
    var rem = data;
    for (var i = 0; i < 10; i++) {
      rem = (rem << 1) ^ ((rem >> 9) * 0x537);
    }
    return ((data << 10) | rem) ^ 0x5412;
  }

  static int _bchVersion(int ver) {
    var rem = ver;
    for (var i = 0; i < 12; i++) {
      rem = (rem << 1) ^ ((rem >> 11) * 0x1F25);
    }
    return (ver << 12) | rem;
  }

  static bool _maskBit(int m, int r, int c) {
    switch (m) {
      case 0:
        return (r + c) % 2 == 0;
      case 1:
        return r % 2 == 0;
      case 2:
        return c % 3 == 0;
      case 3:
        return (r + c) % 3 == 0;
      case 4:
        return ((r ~/ 2) + (c ~/ 3)) % 2 == 0;
      case 5:
        return ((r * c) % 2) + ((r * c) % 3) == 0;
      case 6:
        return (((r * c) % 2) + ((r * c) % 3)) % 2 == 0;
      default:
        return (((r + c) % 2) + ((r * c) % 3)) % 2 == 0;
    }
  }

  static List<List<bool>> encode(String text) {
    var raw = Uint8List.fromList(utf8.encode(text));
    _QrSpec? spec;
    for (final s in _specs) {
      final ccBits = s.ver <= 9 ? 8 : 16;
      if (4 + ccBits + raw.length * 8 <= s.dataCap * 8) {
        spec = s;
        break;
      }
    }
    if (spec == null) {
      raw = raw.sublist(0, 268);
      spec = _specs.last;
    }

    final ver = spec.ver;
    final dataCap = spec.dataCap;
    final ccBits = ver <= 9 ? 8 : 16;

    final bits = <int>[];
    void pushBits(int val, int n) {
      for (var i = n - 1; i >= 0; i--) {
        bits.add((val >> i) & 1);
      }
    }

    pushBits(0x04, 4); // Byte mode
    pushBits(raw.length, ccBits);
    for (final b in raw) {
      pushBits(b, 8);
    }
    final term = (dataCap * 8 - bits.length).clamp(0, 4);
    pushBits(0, term);
    while (bits.length % 8 != 0) {
      bits.add(0);
    }

    final dataBytes = <int>[];
    for (var i = 0; i < bits.length; i += 8) {
      var v = 0;
      for (var j = 0; j < 8; j++) {
        v = (v << 1) | bits[i + j];
      }
      dataBytes.add(v);
    }
    const padCycle = [0xEC, 0x11];
    var pi = 0;
    while (dataBytes.length < dataCap) {
      dataBytes.add(padCycle[pi & 1]);
      pi++;
    }

    final blocks = <List<int>>[];
    final eccs = <List<int>>[];
    var off = 0;
    for (var i = 0; i < spec.b1; i++) {
      final blk = dataBytes.sublist(off, off + spec.d1);
      off += spec.d1;
      blocks.add(blk);
      eccs.add(_rsEncode(blk, spec.ecPerBlock));
    }
    for (var i = 0; i < spec.b2; i++) {
      final blk = dataBytes.sublist(off, off + spec.d2);
      off += spec.d2;
      blocks.add(blk);
      eccs.add(_rsEncode(blk, spec.ecPerBlock));
    }

    final codewords = <int>[];
    final maxD = spec.d1 > spec.d2 ? spec.d1 : spec.d2;
    for (var i = 0; i < maxD; i++) {
      for (final blk in blocks) {
        if (i < blk.length) codewords.add(blk[i]);
      }
    }
    for (var i = 0; i < spec.ecPerBlock; i++) {
      for (final ec in eccs) {
        codewords.add(ec[i]);
      }
    }

    final size = ver * 4 + 17;
    final mat = List<List<bool>>.generate(size, (_) => List<bool>.filled(size, false));
    final isFn = List<List<bool>>.generate(size, (_) => List<bool>.filled(size, false));

    void setFn(int r, int c, bool val) {
      if (r >= 0 && r < size && c >= 0 && c < size) {
        mat[r][c] = val;
        isFn[r][c] = true;
      }
    }

    void drawFinder(int r0, int c0) {
      for (var dr = -1; dr <= 7; dr++) {
        for (var dc = -1; dc <= 7; dc++) {
          final r = r0 + dr;
          final c = c0 + dc;
          if (r >= 0 && r < size && c >= 0 && c < size) {
            final d = (dr - 3).abs() > (dc - 3).abs() ? (dr - 3).abs() : (dc - 3).abs();
            setFn(r, c, d != 2 && d != 4);
          }
        }
      }
    }

    drawFinder(0, 0);
    drawFinder(0, size - 7);
    drawFinder(size - 7, 0);

    for (var i = 8; i < size - 8; i++) {
      setFn(6, i, i % 2 == 0);
      setFn(i, 6, i % 2 == 0);
    }

    final nAl = spec.aligns.length;
    for (var ri = 0; ri < nAl; ri++) {
      for (var ci = 0; ci < nAl; ci++) {
        if ((ri == 0 && ci == 0) || (ri == 0 && ci == nAl - 1) || (ri == nAl - 1 && ci == 0)) {
          continue;
        }
        final r = spec.aligns[ri];
        final c = spec.aligns[ci];
        for (var dr = -2; dr <= 2; dr++) {
          for (var dc = -2; dc <= 2; dc++) {
            final d = dr.abs() > dc.abs() ? dr.abs() : dc.abs();
            setFn(r + dr, c + dc, d != 1);
          }
        }
      }
    }

    for (var i = 0; i < 9; i++) {
      if (i != 6) {
        setFn(8, i, false);
        setFn(i, 8, false);
      }
    }
    for (var i = 0; i < 8; i++) {
      setFn(8, size - 1 - i, false);
      setFn(size - 1 - i, 8, false);
    }
    setFn(size - 8, 8, true);

    if (ver >= 7) {
      final vbits = _bchVersion(ver);
      for (var i = 0; i < 18; i++) {
        final bit = ((vbits >> i) & 1) == 1;
        final a = size - 11 + (i % 3);
        final b = i ~/ 3;
        setFn(a, b, bit);
        setFn(b, a, bit);
      }
    }

    var bitIdx = 0;
    final totalBits = codewords.length * 8;
    var up = true;
    var col = size - 1;
    while (col > 0) {
      if (col == 6) col--;
      for (var i = 0; i < size; i++) {
        final r = up ? (size - 1 - i) : i;
        for (var dc = 0; dc >= -1; dc--) {
          final c = col + dc;
          if (!isFn[r][c]) {
            var bit = false;
            if (bitIdx < totalBits) {
              bit = ((codewords[bitIdx >> 3] >> (7 - (bitIdx & 7))) & 1) == 1;
            }
            mat[r][c] = bit;
            bitIdx++;
          }
        }
      }
      up = !up;
      col -= 2;
    }

    var bestMask = 0;
    var bestPen = 1 << 30;
    for (var m = 0; m < 8; m++) {
      var dark = 0;
      for (var r = 0; r < size; r++) {
        for (var c = 0; c < size; c++) {
          final v = mat[r][c] ^ (!isFn[r][c] && _maskBit(m, r, c));
          if (v) dark++;
        }
      }
      final pen = (dark * 2 - size * size).abs();
      if (pen < bestPen) {
        bestPen = pen;
        bestMask = m;
      }
    }

    for (var r = 0; r < size; r++) {
      for (var c = 0; c < size; c++) {
        if (!isFn[r][c] && _maskBit(bestMask, r, c)) {
          mat[r][c] = !mat[r][c];
        }
      }
    }

    final fmt = _bchFormat(0x01, bestMask); // EC Level L = 01
    for (var i = 0; i < 15; i++) {
      final bit = ((fmt >> i) & 1) == 1;
      if (i < 6) {
        mat[i][8] = bit;
      } else if (i < 8) {
        mat[i + 1][8] = bit;
      } else if (i == 8) {
        mat[8][7] = bit;
      } else {
        mat[8][14 - i] = bit;
      }
      if (i < 8) {
        mat[8][size - 1 - i] = bit;
      } else {
        mat[size - 15 + i][8] = bit;
      }
    }

    return mat;
  }
}

class AurexQrCodeView extends StatelessWidget {
  final String data;
  final double size;

  const AurexQrCodeView({
    super.key,
    required this.data,
    this.size = 220,
  });

  @override
  Widget build(BuildContext context) {
    final matrix = AurexQrEncoder.encode(data.isNotEmpty ? data : 'https://aurex.browser');
    return Container(
      width: size,
      height: size,
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: Colors.white,
        borderRadius: BorderRadius.circular(22),
        boxShadow: [
          BoxShadow(
            color: Colors.black.withValues(alpha: 0.20),
            blurRadius: 18,
            offset: const Offset(0, 6),
          ),
        ],
      ),
      child: CustomPaint(
        painter: _QrMatrixPainter(matrix),
      ),
    );
  }
}

class _QrMatrixPainter extends CustomPainter {
  final List<List<bool>> matrix;
  const _QrMatrixPainter(this.matrix);

  @override
  void paint(Canvas canvas, Size size) {
    final n = matrix.length;
    if (n == 0) return;
    final cell = size.width / n;
    final paint = Paint()
      ..color = const Color(0xFF0E121F)
      ..style = PaintingStyle.fill;

    for (var r = 0; r < n; r++) {
      for (var c = 0; c < n; c++) {
        if (matrix[r][c]) {
          canvas.drawRect(
            Rect.fromLTWH(c * cell, r * cell, cell + 0.35, cell + 0.35),
            paint,
          );
        }
      }
    }
  }

  @override
  bool shouldRepaint(covariant _QrMatrixPainter old) => old.matrix != matrix;
}
