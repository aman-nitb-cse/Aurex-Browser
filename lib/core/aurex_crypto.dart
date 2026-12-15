import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'dart:typed_data';
import 'package:cryptography/cryptography.dart';

/// Aurex Browser Wire Envelope (`AXB4`):
///   [0..3]   4B Magic "AXB4"
///   [4]      1B Flags (0x01 = GZIP compressed, 0x02 = Local export)
///   [5]      1B Kind  (1 = Full Browser Snapshot)
///   [6..21]  16B Random Salt (CSPRNG)
///   [22..33] 12B Random AES-GCM Nonce (CSPRNG)
///   [34..N]  Ciphertext + 16B GCM Auth Tag (AAD = authenticated header [0..21])
class AurexCrypto {
  static const String magic = 'AXB4';
  static const int headerLen = 22;
  static const int nonceLen = 12;
  static const int tagLen = 16;

  static const int flagGzip = 0x01;
  static const int flagLocalExport = 0x02;
  static const int kindSnapshot = 1;

  static final Uint8List hkdfInfo = Uint8List.fromList(utf8.encode('AUREX_BROWSER_KEY_V4'));
  static const String autoKeyPrefix = 'aurex::browser::auto::v4|';

  static final _aesGcm = AesGcm.with256bits();
  static final _hkdf = Hkdf(hmac: Hmac.sha256(), outputLength: 32);
  static final _rng = Random.secure();

  static Uint8List randomBytes(int length) {
    final b = Uint8List(length);
    for (var i = 0; i < length; i++) {
      b[i] = _rng.nextInt(256);
    }
    return b;
  }

  static Future<Uint8List> deriveAccountKey(String accountEmail) async {
    final norm = accountEmail.trim().toLowerCase();
    final id = norm.isNotEmpty ? norm : 'local';
    final digest = await Sha256().hash(utf8.encode('$autoKeyPrefix$id'));
    return Uint8List.fromList(digest.bytes);
  }

  static Future<String> sha256Hex(Uint8List bytes) async {
    final digest = await Sha256().hash(bytes);
    final sb = StringBuffer();
    for (final b in digest.bytes) {
      sb.write(b.toRadixString(16).padLeft(2, '0'));
    }
    return sb.toString();
  }

  static Future<Uint8List> seal({
    required Uint8List plainBytes,
    required Uint8List masterKey,
    int kind = kindSnapshot,
    bool isLocalExport = false,
  }) async {
    final useGzip = plainBytes.length >= 256;
    final payload = useGzip ? Uint8List.fromList(gzip.encode(plainBytes)) : plainBytes;
    final flags = (useGzip ? flagGzip : 0) | (isLocalExport ? flagLocalExport : 0);

    final salt = randomBytes(16);
    final nonce = randomBytes(nonceLen);

    final header = Uint8List(headerLen);
    header.setRange(0, 4, ascii.encode(magic));
    header[4] = flags;
    header[5] = kind;
    header.setRange(6, 22, salt);

    final perBlobKey = await _hkdf.deriveKey(
      secretKey: SecretKey(masterKey),
      nonce: salt,
      info: hkdfInfo,
    );

    final box = await _aesGcm.encrypt(
      payload,
      secretKey: perBlobKey,
      nonce: nonce,
      aad: header,
    );

    final out = Uint8List(headerLen + nonceLen + box.cipherText.length + tagLen);
    var off = 0;
    out.setRange(off, off + headerLen, header);
    off += headerLen;
    out.setRange(off, off + nonceLen, nonce);
    off += nonceLen;
    out.setRange(off, off + box.cipherText.length, box.cipherText);
    off += box.cipherText.length;
    out.setRange(off, off + tagLen, box.mac.bytes);
    return out;
  }

  static Future<Uint8List?> open({
    required Uint8List blob,
    required Uint8List masterKey,
  }) async {
    if (blob.length <= headerLen + nonceLen + tagLen) return null;
    if (ascii.decode(blob.sublist(0, 4), allowInvalid: true) != magic) return null;
    try {
      final header = blob.sublist(0, headerLen);
      final flags = header[4];
      final salt = header.sublist(6, headerLen);
      final nonce = blob.sublist(headerLen, headerLen + nonceLen);
      final ctEnd = blob.length - tagLen;
      final cipherText = blob.sublist(headerLen + nonceLen, ctEnd);
      final mac = Mac(blob.sublist(ctEnd));

      final perBlobKey = await _hkdf.deriveKey(
        secretKey: SecretKey(masterKey),
        nonce: salt,
        info: hkdfInfo,
      );

      final raw = await _aesGcm.decrypt(
        SecretBox(cipherText, nonce: nonce, mac: mac),
        secretKey: perBlobKey,
        aad: header,
      );
      final isGzip = (flags & flagGzip) != 0;
      return isGzip ? Uint8List.fromList(gzip.decode(raw)) : Uint8List.fromList(raw);
    } catch (_) {
      return null;
    }
  }
}
