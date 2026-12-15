import 'dart:math' as math;

class CalcResult {
  final String expression;
  final String formattedAnswer;
  final String detailLabel;

  const CalcResult({
    required this.expression,
    required this.formattedAnswer,
    required this.detailLabel,
  });
}

/// Zero-dependency 0ms Instant Omnibar & Command Palette Calculator:
/// - Scientific arithmetic: `+ - * / ^ % ( )`, `sqrt`, `sin`, `cos`, `tan`, `log`, `ln`, `abs`, `pi`, `e`
/// - Programmer base conversions: `0xFF`, `0b10110`, `255 to hex`, `255 to bin`, `0x1A to dec`
/// - Unit conversions: `10 km to mi`, `37 c to f`, `512 mb to gb`, `72 kg to lb`, `180 cm to ft`, `2 hr to min`
class OmnibarCalculator {
  static CalcResult? evaluate(String raw) {
    final s = raw.trim();
    if (s.length < 2 || s.length > 96) return null;
    if (s.contains('://') || s.startsWith('!')) return null;

    // 1. Programmer base conversions: `255 to hex`, `255 in bin`, `0xFF`, `0b1010`
    final baseRes = _tryBaseConversion(s);
    if (baseRes != null) return baseRes;

    // 2. Unit conversions: `10 km to mi`, `98.6 f to c`, `2.5 gb to mb`
    final unitRes = _tryUnitConversion(s);
    if (unitRes != null) return unitRes;

    // 3. Math expression evaluation (require at least one operator, parens, or math function)
    final hasMathTrigger = RegExp(r'[+\-*/^%()]').hasMatch(s) ||
        RegExp(r'\b(sqrt|sin|cos|tan|log|ln|abs|pi)\b', caseSensitive: false).hasMatch(s);
    if (!hasMathTrigger) return null;
    // Avoid triggering on plain domain/file names or phone numbers without clear math intent
    if (RegExp(r'[a-zA-Z]\.[a-zA-Z]').hasMatch(s)) return null;

    final val = _ExprParser(s).parse();
    if (val == null || val.isNaN || val.isInfinite) return null;

    final formatted = _formatNumber(val);
    if (formatted == s) return null;
    return CalcResult(
      expression: s,
      formattedAnswer: formatted,
      detailLabel: 'Calculator · Tap to copy',
    );
  }

  static CalcResult? _tryBaseConversion(String s) {
    final lower = s.toLowerCase();

    // Direct literal: `0xFF` or `0b101101`
    if (RegExp(r'^0x[0-9a-f]{1,12}$').hasMatch(lower)) {
      final n = int.tryParse(lower.substring(2), radix: 16);
      if (n != null) {
        return CalcResult(
          expression: s,
          formattedAnswer: '$n',
          detailLabel: 'Hex -> Decimal (0b${n.toRadixString(2)}) · Tap to copy',
        );
      }
    }
    if (RegExp(r'^0b[01]{2,48}$').hasMatch(lower)) {
      final n = int.tryParse(lower.substring(2), radix: 2);
      if (n != null) {
        return CalcResult(
          expression: s,
          formattedAnswer: '$n',
          detailLabel: 'Binary -> Decimal (0x${n.toRadixString(16).toUpperCase()}) · Tap to copy',
        );
      }
    }

    // Explicit `255 to hex` / `0xff to bin`
    final m = RegExp(r'^(0x[0-9a-f]+|0b[01]+|\d+)\s+(?:to|in)\s+(hex|bin|oct|dec)$').firstMatch(lower);
    if (m == null) return null;
    final src = m.group(1)!;
    final target = m.group(2)!;
    final int? n;
    if (src.startsWith('0x')) {
      n = int.tryParse(src.substring(2), radix: 16);
    } else if (src.startsWith('0b')) {
      n = int.tryParse(src.substring(2), radix: 2);
    } else {
      n = int.tryParse(src);
    }
    if (n == null) return null;
    switch (target) {
      case 'hex':
        return CalcResult(expression: s, formattedAnswer: '0x${n.toRadixString(16).toUpperCase()}', detailLabel: 'Hexadecimal · Tap to copy');
      case 'bin':
        return CalcResult(expression: s, formattedAnswer: '0b${n.toRadixString(2)}', detailLabel: 'Binary · Tap to copy');
      case 'oct':
        return CalcResult(expression: s, formattedAnswer: '0o${n.toRadixString(8)}', detailLabel: 'Octal · Tap to copy');
      default:
        return CalcResult(expression: s, formattedAnswer: '$n', detailLabel: 'Decimal · Tap to copy');
    }
  }

  static CalcResult? _tryUnitConversion(String s) {
    final m = RegExp(
      r'^(-?\d+(?:\.\d+)?)\s*([a-zA-Z]+)\s+(?:to|in)\s+([a-zA-Z]+)$',
    ).firstMatch(s);
    if (m == null) return null;
    final val = double.tryParse(m.group(1)!);
    if (val == null) return null;
    final from = m.group(2)!.toLowerCase();
    final to = m.group(3)!.toLowerCase();
    if (from == to) return null;

    // Temperature
    final tFrom = _normTemp(from);
    final tTo = _normTemp(to);
    if (tFrom != null && tTo != null) {
      final celsius = tFrom == 'c'
          ? val
          : (tFrom == 'f' ? (val - 32.0) * 5.0 / 9.0 : val - 273.15);
      final out = tTo == 'c'
          ? celsius
          : (tTo == 'f' ? celsius * 9.0 / 5.0 + 32.0 : celsius + 273.15);
      final suffix = tTo == 'c' ? '°C' : (tTo == 'f' ? '°F' : 'K');
      return CalcResult(
        expression: s,
        formattedAnswer: '${_formatNumber(out)} $suffix',
        detailLabel: 'Temperature · Tap to copy',
      );
    }

    // Linear scale tables (value in base unit)
    const lengthMeters = <String, double>{
      'mm': 0.001, 'cm': 0.01, 'm': 1.0, 'km': 1000.0,
      'in': 0.0254, 'inch': 0.0254, 'inches': 0.0254,
      'ft': 0.3048, 'feet': 0.3048, 'yd': 0.9144,
      'mi': 1609.344, 'mile': 1609.344, 'miles': 1609.344,
    };
    const weightGrams = <String, double>{
      'mg': 0.001, 'g': 1.0, 'kg': 1000.0,
      'oz': 28.349523125, 'lb': 453.59237, 'lbs': 453.59237,
    };
    const dataBytes = <String, double>{
      'b': 1.0, 'kb': 1024.0, 'mb': 1048576.0,
      'gb': 1073741824.0, 'tb': 1099511627776.0,
    };
    const timeSec = <String, double>{
      'ms': 0.001, 's': 1.0, 'sec': 1.0, 'min': 60.0, 'mins': 60.0,
      'h': 3600.0, 'hr': 3600.0, 'hrs': 3600.0, 'day': 86400.0, 'days': 86400.0,
    };
    const angleRad = <String, double>{
      'rad': 1.0, 'deg': math.pi / 180.0,
    };

    for (final entry in const [
      ('Length', lengthMeters),
      ('Weight', weightGrams),
      ('Data Size', dataBytes),
      ('Time', timeSec),
      ('Angle', angleRad),
    ]) {
      final tbl = entry.$2;
      if (tbl.containsKey(from) && tbl.containsKey(to)) {
        final out = val * tbl[from]! / tbl[to]!;
        return CalcResult(
          expression: s,
          formattedAnswer: '${_formatNumber(out)} $to',
          detailLabel: '${entry.$1} · Tap to copy',
        );
      }
    }
    return null;
  }

  static String? _normTemp(String u) {
    if (u == 'c' || u == 'celsius') return 'c';
    if (u == 'f' || u == 'fahrenheit') return 'f';
    if (u == 'k' || u == 'kelvin') return 'k';
    return null;
  }

  static String _formatNumber(double v) {
    if ((v - v.roundToDouble()).abs() < 1e-10 && v.abs() < 1e15) {
      return v.round().toString();
    }
    final s = v.toStringAsFixed(6);
    return s.replaceFirst(RegExp(r'\.?0+$'), '');
  }
}

class _ExprParser {
  final String _s;
  int _pos = 0;

  _ExprParser(this._s);

  double? parse() {
    try {
      final v = _parseAddSub();
      _skipWs();
      if (_pos != _s.length) return null;
      return v;
    } catch (_) {
      return null;
    }
  }

  void _skipWs() {
    while (_pos < _s.length && _s.codeUnitAt(_pos) <= 32) {
      _pos++;
    }
  }

  double _parseAddSub() {
    var left = _parseMulDiv();
    while (true) {
      _skipWs();
      if (_pos >= _s.length) break;
      final ch = _s[_pos];
      if (ch == '+') {
        _pos++;
        left += _parseMulDiv();
      } else if (ch == '-') {
        _pos++;
        left -= _parseMulDiv();
      } else {
        break;
      }
    }
    return left;
  }

  double _parseMulDiv() {
    var left = _parsePower();
    while (true) {
      _skipWs();
      if (_pos >= _s.length) break;
      final ch = _s[_pos];
      if (ch == '*' || ch == '×') {
        _pos++;
        left *= _parsePower();
      } else if (ch == '/' || ch == '÷') {
        _pos++;
        final r = _parsePower();
        if (r == 0) throw StateError('div0');
        left /= r;
      } else if (ch == '%') {
        _pos++;
        final r = _parsePower();
        if (r == 0) throw StateError('mod0');
        left %= r;
      } else {
        break;
      }
    }
    return left;
  }

  double _parsePower() {
    final base = _parseUnary();
    _skipWs();
    if (_pos < _s.length && _s[_pos] == '^') {
      _pos++;
      final exp = _parsePower();
      return math.pow(base, exp).toDouble();
    }
    return base;
  }

  double _parseUnary() {
    _skipWs();
    if (_pos < _s.length && _s[_pos] == '+') {
      _pos++;
      return _parseUnary();
    }
    if (_pos < _s.length && _s[_pos] == '-') {
      _pos++;
      return -_parseUnary();
    }
    return _parsePrimary();
  }

  double _parsePrimary() {
    _skipWs();
    if (_pos >= _s.length) throw StateError('eof');

    if (_s[_pos] == '(') {
      _pos++;
      final v = _parseAddSub();
      _skipWs();
      if (_pos >= _s.length || _s[_pos] != ')') throw StateError('paren');
      _pos++;
      return v;
    }

    // Identifier (function or constant)
    if (RegExp(r'[a-zA-Z]').hasMatch(_s[_pos])) {
      final start = _pos;
      while (_pos < _s.length && RegExp(r'[a-zA-Z0-9_]').hasMatch(_s[_pos])) {
        _pos++;
      }
      final name = _s.substring(start, _pos).toLowerCase();
      if (name == 'pi') return math.pi;
      if (name == 'e') return math.e;
      _skipWs();
      if (_pos >= _s.length || _s[_pos] != '(') throw StateError('fn');
      _pos++;
      final arg = _parseAddSub();
      _skipWs();
      if (_pos >= _s.length || _s[_pos] != ')') throw StateError('fn_paren');
      _pos++;
      switch (name) {
        case 'sqrt':
          if (arg < 0) throw StateError('sqrt');
          return math.sqrt(arg);
        case 'abs':
          return arg.abs();
        case 'sin':
          return math.sin(arg);
        case 'cos':
          return math.cos(arg);
        case 'tan':
          return math.tan(arg);
        case 'ln':
          if (arg <= 0) throw StateError('ln');
          return math.log(arg);
        case 'log':
          if (arg <= 0) throw StateError('log');
          return math.log(arg) / math.ln10;
        default:
          throw StateError('unknown_fn');
      }
    }

    // Number literal
    final start = _pos;
    var hasDot = false;
    while (_pos < _s.length) {
      final c = _s[_pos];
      if (c.codeUnitAt(0) >= 48 && c.codeUnitAt(0) <= 57) {
        _pos++;
      } else if (c == '.' && !hasDot) {
        hasDot = true;
        _pos++;
      } else {
        break;
      }
    }
    if (start == _pos) throw StateError('num');
    return double.parse(_s.substring(start, _pos));
  }
}
