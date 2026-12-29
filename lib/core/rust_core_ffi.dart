import 'dart:async';
import 'dart:convert';
import 'dart:ffi';
import 'dart:io';
import 'dart:isolate';
import 'dart:typed_data';

/// Zero-dependency cross-platform Dart FFI bridge to the shared Rust `aurex_core`
/// native library across macOS (`libaurex_core.dylib`), Windows (`aurex_core.dll`),
/// Linux (`libaurex_core.so`), and Android (`libaurex_core.so`).
///
/// Degrades gracefully (`isAvailable == false`) if the native library is not
/// present on the current platform so Flutter tests and UI never crash.
class AurexRustCoreFfi {
  AurexRustCoreFfi._();

  static final AurexRustCoreFfi instance = AurexRustCoreFfi._();

  DynamicLibrary? _lib;
  String? _loadedPath;
  bool _initialized = false;
  bool _hasDlExports = false;
  bool _hasDlWriterExports = false;
  bool _hasDlHttpExports = false;

  late final Pointer<Uint8> Function(int size) _malloc;
  late final void Function(Pointer<Uint8> ptr) _free;

  late final Pointer<Uint8> Function() _coreVersion;
  late final int Function(Pointer<Uint8> rules) _adblockLoadRules;
  late final bool Function(
    Pointer<Uint8> url,
    Pointer<Uint8> sourceUrl,
    Pointer<Uint8> reqType,
  ) _adblockShouldBlock;
  late final Pointer<Uint8> Function(Pointer<Uint8> url) _sanitizeUrl;
  late final void Function(Pointer<Uint8> host, Pointer<Uint8> ip, int ttlSecs)
      _dnsCachePut;
  late final Pointer<Uint8> Function(Pointer<Uint8> host) _dnsCacheGet;
  late final Pointer<Uint8> Function(
    Pointer<Uint8> plaintext,
    Pointer<Uint8> passphrase,
  ) _vaultEncrypt;
  late final Pointer<Uint8> Function(
    Pointer<Uint8> encoded,
    Pointer<Uint8> passphrase,
  ) _vaultDecrypt;
  late final Pointer<Uint8> Function(Pointer<Uint8> manifestJson)
      _parseManifestSummary;
  late final void Function(Pointer<Uint8> ptr) _freeRustString;

  // Optional `aurex-dl` downloader acceleration symbols
  late final Pointer<Uint8> Function(
    Pointer<Uint8> data,
    int dataLen,
    Pointer<Uint8> key,
    Pointer<Uint8> iv,
    Pointer<IntPtr> outLen,
  ) _dlAes128CbcDecrypt;
  late final void Function(Pointer<Uint8> ptr, int len) _dlFreeBytes;
  late final int Function(Pointer<Uint8> data, int dataLen, bool isFmp4)
      _dlStripMediaPrefixOffset;
  late final Pointer<Uint8> Function(Pointer<Uint8> path) _dlFileSha256;
  late final Pointer<Uint8> Function(Pointer<Uint8> path) _dlSniffExtension;
  late final int Function(
    Pointer<Uint8> partsNewline,
    Pointer<Uint8> outPath,
    bool deleteParts,
  ) _dlConcatFiles;
  late final int Function(Pointer<Uint8> path, int preallocateBytes) _dlOpenWriter;
  late final bool Function(int handle, int offset, Pointer<Uint8> data, int dataLen) _dlPwriteAt;
  late final bool Function(int handle) _dlFlushWriter;
  late final void Function(int handle) _dlCloseWriter;
  void Function(int handle)? _dlCancelWriter;
  late final Pointer<Uint8> Function(
    Pointer<Uint8> url,
    Pointer<Uint8> headers,
    int timeoutMs,
    int maxBytes,
    Pointer<Uint16> outStatus,
    Pointer<IntPtr> outLen,
  ) _dlHttpFetchBytes;
  late final int Function(
    Pointer<Uint8> url,
    Pointer<Uint8> headers,
    int writerHandle,
    int offset,
    int maxBytes,
    int timeoutMs,
    Pointer<Uint16> outStatus,
  ) _dlHttpFetchToWriter;
  int Function(
    Pointer<Uint8> url,
    Pointer<Uint8> headers,
    Pointer<Uint8> outPath,
    Pointer<Uint8> key,
    Pointer<Uint8> iv,
    bool isFmp4,
    int timeoutMs,
    int maxBytes,
    Pointer<Uint16> outStatus,
  )? _dlHttpFetchSegmentToFile;

  // Optional native AXB4 backup crypto symbols (HKDF-SHA256 + PBKDF2 + AES-256-GCM)
  Pointer<Uint8> Function(
    Pointer<Uint8> payload,
    int payloadLen,
    int flags,
    Pointer<Uint8> email,
    Pointer<Uint8> passphrase,
    Pointer<IntPtr> outLen,
  )? _axb4Encrypt;
  Pointer<Uint8> Function(
    Pointer<Uint8> blob,
    int blobLen,
    Pointer<Uint8> email,
    Pointer<Uint8> passphrase,
    Pointer<Uint8> outFlags,
    Pointer<IntPtr> outLen,
  )? _axb4Decrypt;
  Pointer<Uint8> Function(Pointer<Uint8> data, int dataLen)? _sha256Hex;

  // Optional Tier 2 native DoH, Subtitle & HLS parser symbols
  Pointer<Uint8> Function(Pointer<Uint8> endpoint, Pointer<Uint8> host, int timeoutMs)? _dnsResolveDoh;
  Pointer<Uint8> Function(Pointer<Uint8> raw)? _subtitleParse;
  Pointer<Uint8> Function(Pointer<Uint8> playlistUrl, Pointer<Uint8> body)? _hlsParseMedia;

  // Optional unified Rust AdultFilter symbols
  int Function(Pointer<Uint8> text)? _adultLoadDomains;
  int Function()? _adultDomainCount;
  void Function(Pointer<Uint8> csv)? _adultSetUserAllowed;
  void Function(Pointer<Uint8> host)? _adultAllowSession;
  void Function()? _adultClearSession;
  bool Function(Pointer<Uint8> host)? _adultIsSessionUnlocked;
  bool Function(Pointer<Uint8> host)? _adultIsListed;
  bool Function(Pointer<Uint8> host)? _adultIsAllowlisted;
  bool Function(Pointer<Uint8> host)? _adultSkipsPageScan;
  bool Function(Pointer<Uint8> host)? _adultIsAdultHost;
  bool Function(Pointer<Uint8> url)? _adultMatchesUrl;

  bool get isAvailable => _lib != null;
  bool get hasDownloaderAcceleration => _lib != null && _hasDlExports;
  bool get hasWriterAcceleration => _lib != null && _hasDlWriterExports;
  bool get hasHttpAcceleration => _lib != null && _hasDlHttpExports;
  bool get hasSegmentFileAcceleration => _lib != null && _dlHttpFetchSegmentToFile != null;
  bool get hasAxb4CryptoAcceleration =>
      _lib != null && _hasDlExports && _axb4Encrypt != null && _axb4Decrypt != null;
  bool get hasCryptoUtilityAcceleration =>
      _lib != null && _sha256Hex != null;
  bool get hasAdultFilterAcceleration =>
      _lib != null && _adultMatchesUrl != null && _adultIsAdultHost != null;
  bool get hasDohAcceleration => _lib != null && _dnsResolveDoh != null;
  bool get hasSubtitleAcceleration => _lib != null && _subtitleParse != null;
  bool get hasHlsParserAcceleration => _lib != null && _hlsParseMedia != null;

  /// Loads `aurex_core` from an explicit path (useful for desktop dev & tests)
  /// or searches standard OS library paths automatically.
  bool init({String? customLibraryPath}) {
    if (_initialized && _lib != null) return true;
    _initialized = true;

    final candidates = <String>[
      if (customLibraryPath != null && customLibraryPath.isNotEmpty)
        customLibraryPath,
      if (Platform.isMacOS) ...[
        'libaurex_core.dylib',
        'rust/aurex_core/target/release/libaurex_core.dylib',
        'rust/aurex_core/target/debug/libaurex_core.dylib',
        ..._macBundleAndWorkspaceCandidates(),
      ] else if (Platform.isWindows) ...[
        'aurex_core.dll',
        'rust/aurex_core/target/release/aurex_core.dll',
      ] else ...[
        'libaurex_core.so',
        'rust/aurex_core/target/release/libaurex_core.so',
      ],
    ];

    DynamicLibrary? loaded;
    String? matchedPath;
    for (final path in candidates) {
      try {
        loaded = DynamicLibrary.open(path);
        matchedPath = path;
        break;
      } catch (_) {
        // Try next candidate path.
      }
    }
    if (loaded == null) return false;
    _loadedPath = matchedPath;

    try {
      final libc = Platform.isWindows
          ? DynamicLibrary.open('msvcrt.dll')
          : DynamicLibrary.process();
      _malloc = libc.lookupFunction<Pointer<Uint8> Function(IntPtr),
          Pointer<Uint8> Function(int)>('malloc');
      _free = libc.lookupFunction<Void Function(Pointer<Uint8>),
          void Function(Pointer<Uint8>)>('free');

      _coreVersion = loaded.lookupFunction<Pointer<Uint8> Function(),
          Pointer<Uint8> Function()>('aurex_core_version');
      _adblockLoadRules = loaded.lookupFunction<
          Int32 Function(Pointer<Uint8>),
          int Function(Pointer<Uint8>)>('aurex_adblock_load_rules');
      _adblockShouldBlock = loaded.lookupFunction<
          Bool Function(Pointer<Uint8>, Pointer<Uint8>, Pointer<Uint8>),
          bool Function(Pointer<Uint8>, Pointer<Uint8>, Pointer<Uint8>)>(
        'aurex_adblock_should_block',
      );
      _sanitizeUrl = loaded.lookupFunction<
          Pointer<Uint8> Function(Pointer<Uint8>),
          Pointer<Uint8> Function(Pointer<Uint8>)>('aurex_sanitize_url');
      _dnsCachePut = loaded.lookupFunction<
          Void Function(Pointer<Uint8>, Pointer<Uint8>, Uint64),
          void Function(Pointer<Uint8>, Pointer<Uint8>, int)>(
        'aurex_dns_cache_put',
      );
      _dnsCacheGet = loaded.lookupFunction<
          Pointer<Uint8> Function(Pointer<Uint8>),
          Pointer<Uint8> Function(Pointer<Uint8>)>('aurex_dns_cache_get');
      _vaultEncrypt = loaded.lookupFunction<
          Pointer<Uint8> Function(Pointer<Uint8>, Pointer<Uint8>),
          Pointer<Uint8> Function(Pointer<Uint8>, Pointer<Uint8>)>(
        'aurex_vault_encrypt',
      );
      _vaultDecrypt = loaded.lookupFunction<
          Pointer<Uint8> Function(Pointer<Uint8>, Pointer<Uint8>),
          Pointer<Uint8> Function(Pointer<Uint8>, Pointer<Uint8>)>(
        'aurex_vault_decrypt',
      );
      _parseManifestSummary = loaded.lookupFunction<
          Pointer<Uint8> Function(Pointer<Uint8>),
          Pointer<Uint8> Function(Pointer<Uint8>)>(
        'aurex_parse_manifest_summary',
      );
      _freeRustString = loaded.lookupFunction<Void Function(Pointer<Uint8>),
          void Function(Pointer<Uint8>)>('aurex_free_string');

      try {
        _dlAes128CbcDecrypt = loaded.lookupFunction<
            Pointer<Uint8> Function(Pointer<Uint8>, IntPtr, Pointer<Uint8>,
                Pointer<Uint8>, Pointer<IntPtr>),
            Pointer<Uint8> Function(Pointer<Uint8>, int, Pointer<Uint8>,
                Pointer<Uint8>, Pointer<IntPtr>)>(
          'aurex_dl_aes128_cbc_decrypt',
        );
        _dlFreeBytes = loaded.lookupFunction<
            Void Function(Pointer<Uint8>, IntPtr),
            void Function(Pointer<Uint8>, int)>('aurex_dl_free_bytes');
        _dlStripMediaPrefixOffset = loaded.lookupFunction<
            IntPtr Function(Pointer<Uint8>, IntPtr, Bool),
            int Function(Pointer<Uint8>, int, bool)>(
          'aurex_dl_strip_media_prefix_offset',
        );
        _dlFileSha256 = loaded.lookupFunction<
            Pointer<Uint8> Function(Pointer<Uint8>),
            Pointer<Uint8> Function(Pointer<Uint8>)>('aurex_dl_file_sha256');
        _dlSniffExtension = loaded.lookupFunction<
            Pointer<Uint8> Function(Pointer<Uint8>),
            Pointer<Uint8> Function(Pointer<Uint8>)>('aurex_dl_sniff_extension');
        _dlConcatFiles = loaded.lookupFunction<
            Int64 Function(Pointer<Uint8>, Pointer<Uint8>, Bool),
            int Function(Pointer<Uint8>, Pointer<Uint8>, bool)>(
          'aurex_dl_concat_files',
        );
        _hasDlExports = true;
      } catch (_) {
        _hasDlExports = false;
      }

      try {
        _dlOpenWriter = loaded.lookupFunction<
            Int64 Function(Pointer<Uint8>, Uint64),
            int Function(Pointer<Uint8>, int)>('aurex_dl_open_writer');
        _dlPwriteAt = loaded.lookupFunction<
            Bool Function(Int64, Uint64, Pointer<Uint8>, IntPtr),
            bool Function(int, int, Pointer<Uint8>, int)>('aurex_dl_pwrite_at');
        _dlFlushWriter = loaded.lookupFunction<
            Bool Function(Int64),
            bool Function(int)>('aurex_dl_flush_writer');
        _dlCloseWriter = loaded.lookupFunction<
            Void Function(Int64),
            void Function(int)>('aurex_dl_close_writer');
        try {
          _dlCancelWriter = loaded.lookupFunction<
              Void Function(Int64),
              void Function(int)>('aurex_dl_cancel_writer');
        } catch (_) {
          _dlCancelWriter = null;
        }
        _hasDlWriterExports = true;
      } catch (_) {
        _hasDlWriterExports = false;
      }

      try {
        _dlHttpFetchBytes = loaded.lookupFunction<
            Pointer<Uint8> Function(Pointer<Uint8>, Pointer<Uint8>, Uint64,
                IntPtr, Pointer<Uint16>, Pointer<IntPtr>),
            Pointer<Uint8> Function(Pointer<Uint8>, Pointer<Uint8>, int, int,
                Pointer<Uint16>, Pointer<IntPtr>)>(
          'aurex_dl_http_fetch_bytes',
        );
        _dlHttpFetchToWriter = loaded.lookupFunction<
            Int64 Function(Pointer<Uint8>, Pointer<Uint8>, Int64, Uint64,
                Uint64, Uint64, Pointer<Uint16>),
            int Function(Pointer<Uint8>, Pointer<Uint8>, int, int, int, int,
                Pointer<Uint16>)>(
          'aurex_dl_http_fetch_to_writer',
        );
        try {
          _dlHttpFetchSegmentToFile = loaded.lookupFunction<
              Int64 Function(
                  Pointer<Uint8>,
                  Pointer<Uint8>,
                  Pointer<Uint8>,
                  Pointer<Uint8>,
                  Pointer<Uint8>,
                  Bool,
                  Uint64,
                  IntPtr,
                  Pointer<Uint16>),
              int Function(
                  Pointer<Uint8>,
                  Pointer<Uint8>,
                  Pointer<Uint8>,
                  Pointer<Uint8>,
                  Pointer<Uint8>,
                  bool,
                  int,
                  int,
                  Pointer<Uint16>)>(
            'aurex_dl_http_fetch_segment_to_file',
          );
        } catch (_) {
          _dlHttpFetchSegmentToFile = null;
        }
        _hasDlHttpExports = true;
      } catch (_) {
        _hasDlHttpExports = false;
      }

      try {
        _axb4Encrypt = loaded.lookupFunction<
            Pointer<Uint8> Function(Pointer<Uint8>, IntPtr, Uint8,
                Pointer<Uint8>, Pointer<Uint8>, Pointer<IntPtr>),
            Pointer<Uint8> Function(Pointer<Uint8>, int, int, Pointer<Uint8>,
                Pointer<Uint8>, Pointer<IntPtr>)>('aurex_axb4_encrypt');
        _axb4Decrypt = loaded.lookupFunction<
            Pointer<Uint8> Function(Pointer<Uint8>, IntPtr, Pointer<Uint8>,
                Pointer<Uint8>, Pointer<Uint8>, Pointer<IntPtr>),
            Pointer<Uint8> Function(Pointer<Uint8>, int, Pointer<Uint8>,
                Pointer<Uint8>, Pointer<Uint8>, Pointer<IntPtr>)>(
          'aurex_axb4_decrypt',
        );
      } catch (_) {
        _axb4Encrypt = null;
        _axb4Decrypt = null;
      }

      try {
        _sha256Hex = loaded.lookupFunction<
            Pointer<Uint8> Function(Pointer<Uint8>, IntPtr),
            Pointer<Uint8> Function(Pointer<Uint8>, int)>('aurex_sha256_hex');
      } catch (_) {
        _sha256Hex = null;
      }

      try {
        _dnsResolveDoh = loaded.lookupFunction<
            Pointer<Uint8> Function(Pointer<Uint8>, Pointer<Uint8>, Uint64),
            Pointer<Uint8> Function(Pointer<Uint8>, Pointer<Uint8>, int)>(
          'aurex_dns_resolve_doh',
        );
      } catch (_) {
        _dnsResolveDoh = null;
      }

      try {
        _subtitleParse = loaded.lookupFunction<
            Pointer<Uint8> Function(Pointer<Uint8>),
            Pointer<Uint8> Function(Pointer<Uint8>)>('aurex_subtitle_parse');
      } catch (_) {
        _subtitleParse = null;
      }

      try {
        _hlsParseMedia = loaded.lookupFunction<
            Pointer<Uint8> Function(Pointer<Uint8>, Pointer<Uint8>),
            Pointer<Uint8> Function(Pointer<Uint8>, Pointer<Uint8>)>(
          'aurex_hls_parse_media',
        );
      } catch (_) {
        _hlsParseMedia = null;
      }

      try {
        _adultLoadDomains = loaded.lookupFunction<
            Int32 Function(Pointer<Uint8>),
            int Function(Pointer<Uint8>)>('aurex_adult_load_domains');
        _adultDomainCount = loaded.lookupFunction<Int32 Function(),
            int Function()>('aurex_adult_domain_count');
        _adultSetUserAllowed = loaded.lookupFunction<
            Void Function(Pointer<Uint8>),
            void Function(Pointer<Uint8>)>('aurex_adult_set_user_allowed');
        _adultAllowSession = loaded.lookupFunction<
            Void Function(Pointer<Uint8>),
            void Function(Pointer<Uint8>)>('aurex_adult_allow_session');
        _adultClearSession = loaded.lookupFunction<Void Function(),
            void Function()>('aurex_adult_clear_session');
        _adultIsSessionUnlocked = loaded.lookupFunction<
            Bool Function(Pointer<Uint8>),
            bool Function(Pointer<Uint8>)>('aurex_adult_is_session_unlocked');
        _adultIsListed = loaded.lookupFunction<
            Bool Function(Pointer<Uint8>),
            bool Function(Pointer<Uint8>)>('aurex_adult_is_listed');
        _adultIsAllowlisted = loaded.lookupFunction<
            Bool Function(Pointer<Uint8>),
            bool Function(Pointer<Uint8>)>('aurex_adult_is_allowlisted');
        _adultSkipsPageScan = loaded.lookupFunction<
            Bool Function(Pointer<Uint8>),
            bool Function(Pointer<Uint8>)>('aurex_adult_skips_page_scan');
        _adultIsAdultHost = loaded.lookupFunction<
            Bool Function(Pointer<Uint8>),
            bool Function(Pointer<Uint8>)>('aurex_adult_is_adult_host');
        _adultMatchesUrl = loaded.lookupFunction<
            Bool Function(Pointer<Uint8>),
            bool Function(Pointer<Uint8>)>('aurex_adult_matches_url');
      } catch (_) {
        _adultLoadDomains = null;
        _adultDomainCount = null;
        _adultSetUserAllowed = null;
        _adultAllowSession = null;
        _adultClearSession = null;
        _adultIsSessionUnlocked = null;
        _adultIsListed = null;
        _adultIsAllowlisted = null;
        _adultSkipsPageScan = null;
        _adultIsAdultHost = null;
        _adultMatchesUrl = null;
      }

      _lib = loaded;
      return true;
    } catch (_) {
      _lib = null;
      return false;
    }
  }

  Pointer<Uint8> _toCString(String input) {
    final bytes = utf8.encode(input);
    final ptr = _malloc(bytes.length + 1);
    final view = ptr.asTypedList(bytes.length + 1);
    view.setAll(0, bytes);
    view[bytes.length] = 0;
    return ptr;
  }

  String? _consumeRustString(Pointer<Uint8> ptr) {
    if (ptr == nullptr) return null;
    try {
      var len = 0;
      while (ptr[len] != 0) {
        len++;
      }
      return utf8.decode(ptr.asTypedList(len), allowMalformed: true);
    } finally {
      _freeRustString(ptr);
    }
  }

  String version() {
    if (!isAvailable) return 'dart-fallback';
    return _consumeRustString(_coreVersion()) ?? 'unavailable';
  }

  int loadAdblockRules(String rulesText) {
    if (!isAvailable) return 0;
    final p = _toCString(rulesText);
    try {
      return _adblockLoadRules(p);
    } finally {
      _free(p);
    }
  }

  bool shouldBlock(
    String url,
    String sourceUrl, {
    String requestType = 'other',
  }) {
    if (!isAvailable) return false;
    final u = _toCString(url);
    final s = _toCString(sourceUrl);
    final t = _toCString(requestType);
    try {
      return _adblockShouldBlock(u, s, t);
    } finally {
      _free(u);
      _free(s);
      _free(t);
    }
  }

  String sanitizeUrl(String url) {
    if (!isAvailable) return url;
    final p = _toCString(url);
    try {
      return _consumeRustString(_sanitizeUrl(p)) ?? url;
    } finally {
      _free(p);
    }
  }

  void dnsCachePut(String host, String ip, {int ttlSecs = 300}) {
    if (!isAvailable) return;
    final h = _toCString(host);
    final i = _toCString(ip);
    try {
      _dnsCachePut(h, i, ttlSecs);
    } finally {
      _free(h);
      _free(i);
    }
  }

  String? dnsCacheGet(String host) {
    if (!isAvailable) return null;
    final h = _toCString(host);
    try {
      return _consumeRustString(_dnsCacheGet(h));
    } finally {
      _free(h);
    }
  }

  String? vaultEncrypt(String plaintext, String passphrase) {
    if (!isAvailable) return null;
    final pt = _toCString(plaintext);
    final pass = _toCString(passphrase);
    try {
      return _consumeRustString(_vaultEncrypt(pt, pass));
    } finally {
      _free(pt);
      _free(pass);
    }
  }

  String? vaultDecrypt(String encoded, String passphrase) {
    if (!isAvailable) return null;
    final enc = _toCString(encoded);
    final pass = _toCString(passphrase);
    try {
      return _consumeRustString(_vaultDecrypt(enc, pass));
    } finally {
      _free(enc);
      _free(pass);
    }
  }

  Map<String, dynamic>? parseManifestSummary(String manifestJson) {
    if (!isAvailable) return null;
    final raw = _toCString(manifestJson);
    try {
      final out = _consumeRustString(_parseManifestSummary(raw));
      if (out == null || out.isEmpty) return null;
      final decoded = jsonDecode(out);
      return decoded is Map<String, dynamic> ? decoded : null;
    } catch (_) {
      return null;
    } finally {
      _free(raw);
    }
  }

  /// Hardware-accelerated AES-128-CBC decrypt (ARMv8 Crypto / x86 AES-NI).
  /// Returns `null` if native Rust acceleration is unavailable or decryption fails.
  Uint8List? dlAes128CbcDecrypt(Uint8List data, Uint8List key, Uint8List iv) {
    if (!hasDownloaderAcceleration || data.isEmpty || key.length != 16 || iv.length != 16) {
      return null;
    }
    final dataPtr = _malloc(data.length);
    final keyPtr = _malloc(16);
    final ivPtr = _malloc(16);
    final outLenPtr = _malloc(sizeOf<IntPtr>()).cast<IntPtr>();
    try {
      dataPtr.asTypedList(data.length).setAll(0, data);
      keyPtr.asTypedList(16).setAll(0, key);
      ivPtr.asTypedList(16).setAll(0, iv);
      outLenPtr.value = 0;
      final outPtr = _dlAes128CbcDecrypt(dataPtr, data.length, keyPtr, ivPtr, outLenPtr);
      if (outPtr == nullptr) return null;
      final outLen = outLenPtr.value;
      try {
        if (outLen <= 0) return Uint8List(0);
        return Uint8List.fromList(outPtr.asTypedList(outLen));
      } finally {
        _dlFreeBytes(outPtr, outLen);
      }
    } catch (_) {
      return null;
    } finally {
      _free(dataPtr);
      _free(keyPtr);
      _free(ivPtr);
      _free(outLenPtr.cast<Uint8>());
    }
  }

  /// SIMD `memchr` disguised media header scanner (returns offset to real TS/fMP4 start).
  /// Returns `null` if native Rust acceleration is unavailable.
  int? dlStripMediaPrefixOffset(Uint8List data, {required bool isFmp4}) {
    if (!hasDownloaderAcceleration || data.length < 16) return null;
    final scanLen = data.length > 16800 ? 16800 : data.length;
    final ptr = _malloc(scanLen);
    try {
      ptr.asTypedList(scanLen).setRange(0, scanLen, data);
      return _dlStripMediaPrefixOffset(ptr, scanLen, isFmp4);
    } catch (_) {
      return null;
    } finally {
      _free(ptr);
    }
  }

  /// Hardware-accelerated streaming SHA-256 hex digest of a file on disk.
  String? dlFileSha256(String path) {
    if (!hasDownloaderAcceleration || path.isEmpty) return null;
    final p = _toCString(path);
    try {
      return _consumeRustString(_dlFileSha256(p));
    } finally {
      _free(p);
    }
  }

  /// Deep magic-byte + ZIP-entry extension sniffer (returns e.g. `apk`, `mp4`, `pdf`).
  String? dlSniffExtension(String path) {
    if (!hasDownloaderAcceleration || path.isEmpty) return null;
    final p = _toCString(path);
    try {
      return _consumeRustString(_dlSniffExtension(p));
    } finally {
      _free(p);
    }
  }

  /// Native Rust buffered file concatenation for HLS/DASH segments (off Dart GC).
  /// Returns total bytes written, or `-1` if unavailable/failed.
  int dlConcatFiles(List<String> partPaths, String outPath, {bool deleteParts = true}) {
    if (!hasDownloaderAcceleration || partPaths.isEmpty || outPath.isEmpty) return -1;
    final joined = _toCString(partPaths.join('\n'));
    final out = _toCString(outPath);
    try {
      return _dlConcatFiles(joined, out, deleteParts);
    } finally {
      _free(joined);
      _free(out);
    }
  }

  /// Opens a native Rust lock-free direct-offset `pwrite` file handle.
  /// Returns a positive handle ID, or `-1` if unavailable/failed.
  int dlOpenWriter(String path, {int preallocateBytes = 0}) {
    if (!hasWriterAcceleration || path.isEmpty) return -1;
    final p = _toCString(path);
    try {
      return _dlOpenWriter(p, preallocateBytes < 0 ? 0 : preallocateBytes);
    } finally {
      _free(p);
    }
  }

  /// Lock-free positional write at exact `offset` via OS `pwrite`.
  bool dlPwriteAt(int handle, int offset, Uint8List bytes) {
    if (!hasWriterAcceleration || handle <= 0 || offset < 0) return false;
    if (bytes.isEmpty) return true;
    final ptr = _malloc(bytes.length);
    try {
      ptr.asTypedList(bytes.length).setAll(0, bytes);
      return _dlPwriteAt(handle, offset, ptr, bytes.length);
    } catch (_) {
      return false;
    } finally {
      _free(ptr);
    }
  }

  /// Flushes dirty kernel pages for an open Rust direct-offset writer handle.
  bool dlFlushWriter(int handle) {
    if (!hasWriterAcceleration || handle <= 0) return false;
    return _dlFlushWriter(handle);
  }

  /// Immediately signals all in-flight Rust HTTP reads on `handle` to abort (<50 ms).
  void dlCancelWriter(int handle) {
    if (!hasWriterAcceleration || handle <= 0) return;
    _dlCancelWriter?.call(handle);
  }

  /// Flushes and closes an open Rust direct-offset writer handle.
  void dlCloseWriter(int handle) {
    if (!hasWriterAcceleration || handle <= 0) return;
    _dlCloseWriter(handle);
  }

  static String _formatHeaderLines(Map<String, String> headers) {
    if (headers.isEmpty) return '';
    final sb = StringBuffer();
    headers.forEach((k, v) {
      if (k.isNotEmpty && v.isNotEmpty) {
        sb.write(k);
        sb.write(': ');
        sb.writeln(v);
      }
    });
    return sb.toString();
  }

  /// Synchronous Rust HTTP/2 + rustls fetch (call via [dlHttpFetchBytesAsync] on UI isolate).
  ({int statusCode, Uint8List? bytes}) dlHttpFetchBytes(
    String url, {
    Map<String, String> headers = const {},
    int timeoutMs = 15000,
    int maxBytes = 0,
  }) {
    if (!hasHttpAcceleration || url.isEmpty) {
      return (statusCode: 0, bytes: null);
    }
    final u = _toCString(url);
    final h = _toCString(_formatHeaderLines(headers));
    final statusPtr = _malloc(sizeOf<Uint16>()).cast<Uint16>();
    final lenPtr = _malloc(sizeOf<IntPtr>()).cast<IntPtr>();
    try {
      statusPtr.value = 0;
      lenPtr.value = 0;
      final outPtr = _dlHttpFetchBytes(u, h, timeoutMs, maxBytes, statusPtr, lenPtr);
      final status = statusPtr.value;
      if (outPtr == nullptr) return (statusCode: status, bytes: null);
      final outLen = lenPtr.value;
      try {
        if (outLen <= 0) return (statusCode: status, bytes: Uint8List(0));
        return (statusCode: status, bytes: Uint8List.fromList(outPtr.asTypedList(outLen)));
      } finally {
        _dlFreeBytes(outPtr, outLen);
      }
    } catch (_) {
      return (statusCode: 0, bytes: null);
    } finally {
      _free(u);
      _free(h);
      _free(statusPtr.cast<Uint8>());
      _free(lenPtr.cast<Uint8>());
    }
  }

  /// Synchronous Rust HTTP/2 stream directly into an open Rust `pwrite` writer handle.
  ({int statusCode, int bytesWritten}) dlHttpFetchToWriter(
    String url,
    int writerHandle,
    int offset, {
    Map<String, String> headers = const {},
    int maxBytes = 0,
    int timeoutMs = 25000,
  }) {
    if (!hasHttpAcceleration || url.isEmpty || writerHandle <= 0 || offset < 0) {
      return (statusCode: 0, bytesWritten: -1);
    }
    final u = _toCString(url);
    final h = _toCString(_formatHeaderLines(headers));
    final statusPtr = _malloc(sizeOf<Uint16>()).cast<Uint16>();
    try {
      statusPtr.value = 0;
      final written = _dlHttpFetchToWriter(
        u,
        h,
        writerHandle,
        offset,
        maxBytes < 0 ? 0 : maxBytes,
        timeoutMs,
        statusPtr,
      );
      return (statusCode: statusPtr.value, bytesWritten: written);
    } catch (_) {
      return (statusCode: 0, bytesWritten: -1);
    } finally {
      _free(u);
      _free(h);
      _free(statusPtr.cast<Uint8>());
    }
  }

  /// Non-blocking Rust HTTP/2 + rustls fetch on the persistent reusable worker pool
  /// (zero isolate spawn overhead, shares process-wide Rust HTTP/2 connection pool).
  Future<({int statusCode, Uint8List? bytes})> dlHttpFetchBytesAsync(
    String url, {
    Map<String, String> headers = const {},
    int timeoutMs = 15000,
    int maxBytes = 0,
  }) async {
    if (!hasHttpAcceleration || url.isEmpty) {
      return (statusCode: 0, bytes: null);
    }
    try {
      final raw = await _RustWorkerPool.instance.call(_loadedPath, <String, Object?>{
        'op': 'httpBytes',
        'url': url,
        'headers': Map<String, String>.from(headers),
        'timeoutMs': timeoutMs,
        'maxBytes': maxBytes,
      });
      if (raw is List && raw.length == 2) {
        return (
          statusCode: (raw[0] as int?) ?? 0,
          bytes: raw[1] as Uint8List?,
        );
      }
    } catch (_) {}
    return (statusCode: 0, bytes: null);
  }

  /// Non-blocking Rust parallel HTTP/1.1 stream directly into an open Rust `pwrite` writer handle
  /// on the persistent reusable worker pool (zero Dart heap copies, zero isolate spawn overhead).
  Future<({int statusCode, int bytesWritten})> dlHttpFetchToWriterAsync(
    String url,
    int writerHandle,
    int offset, {
    Map<String, String> headers = const {},
    int maxBytes = 0,
    int timeoutMs = 25000,
  }) async {
    if (!hasHttpAcceleration || url.isEmpty || writerHandle <= 0 || offset < 0) {
      return (statusCode: 0, bytesWritten: -1);
    }
    try {
      final raw = await _RustWorkerPool.instance.call(_loadedPath, <String, Object?>{
        'op': 'httpWriter',
        'url': url,
        'headers': Map<String, String>.from(headers),
        'handle': writerHandle,
        'offset': offset,
        'maxBytes': maxBytes,
        'timeoutMs': timeoutMs,
      });
      if (raw is List && raw.length == 2) {
        return (
          statusCode: (raw[0] as int?) ?? 0,
          bytesWritten: (raw[1] as int?) ?? -1,
        );
      }
    } catch (_) {}
    return (statusCode: 0, bytesWritten: -1);
  }

  /// Synchronous single-shot Rust HLS/DASH segment fetch + AES-128 decrypt + strip + disk write.
  ({int statusCode, int bytesWritten}) dlHttpFetchSegmentToFile(
    String url,
    String outPath, {
    Map<String, String> headers = const {},
    Uint8List? key,
    Uint8List? iv,
    bool isFmp4 = false,
    int timeoutMs = 15000,
    int maxBytes = 0,
  }) {
    final fn = _dlHttpFetchSegmentToFile;
    if (fn == null || url.isEmpty || outPath.isEmpty) {
      return (statusCode: 0, bytesWritten: -1);
    }
    final u = _toCString(url);
    final h = _toCString(_formatHeaderLines(headers));
    final p = _toCString(outPath);
    final statusPtr = _malloc(sizeOf<Uint16>()).cast<Uint16>();
    Pointer<Uint8> keyPtr = nullptr;
    Pointer<Uint8> ivPtr = nullptr;
    try {
      statusPtr.value = 0;
      if (key != null && key.length == 16 && iv != null && iv.length == 16) {
        keyPtr = _malloc(16);
        ivPtr = _malloc(16);
        keyPtr.asTypedList(16).setAll(0, key);
        ivPtr.asTypedList(16).setAll(0, iv);
      }
      final written = fn(u, h, p, keyPtr, ivPtr, isFmp4, timeoutMs, maxBytes, statusPtr);
      return (statusCode: statusPtr.value, bytesWritten: written);
    } catch (_) {
      return (statusCode: 0, bytesWritten: -1);
    } finally {
      _free(u);
      _free(h);
      _free(p);
      _free(statusPtr.cast<Uint8>());
      if (keyPtr != nullptr) _free(keyPtr);
      if (ivPtr != nullptr) _free(ivPtr);
    }
  }

  /// Non-blocking single-shot Rust HLS/DASH segment fetch + AES-128 decrypt + strip + disk write
  /// on the persistent 8-worker isolate pool (zero Dart heap bytes, zero UI isolate work).
  Future<({int statusCode, int bytesWritten})> dlHttpFetchSegmentToFileAsync(
    String url,
    String outPath, {
    Map<String, String> headers = const {},
    Uint8List? key,
    Uint8List? iv,
    bool isFmp4 = false,
    int timeoutMs = 15000,
    int maxBytes = 0,
  }) async {
    if (!hasSegmentFileAcceleration || url.isEmpty || outPath.isEmpty) {
      return (statusCode: 0, bytesWritten: -1);
    }
    try {
      final raw = await _RustWorkerPool.instance.call(_loadedPath, <String, Object?>{
        'op': 'httpSegment',
        'url': url,
        'outPath': outPath,
        'headers': Map<String, String>.from(headers),
        'key': key,
        'iv': iv,
        'isFmp4': isFmp4,
        'timeoutMs': timeoutMs,
        'maxBytes': maxBytes,
      });
      if (raw is List && raw.length == 2) {
        return (
          statusCode: (raw[0] as int?) ?? 0,
          bytesWritten: (raw[1] as int?) ?? -1,
        );
      }
    } catch (_) {}
    return (statusCode: 0, bytesWritten: -1);
  }

  /// Non-blocking kernel zero-copy file concatenation off the UI isolate (0 dropped frames).
  Future<int> dlConcatFilesAsync(
    List<String> partPaths,
    String outPath, {
    bool deleteParts = true,
  }) async {
    if (!hasDownloaderAcceleration || partPaths.isEmpty || outPath.isEmpty) return -1;
    try {
      final raw = await _RustWorkerPool.instance.callUtility(_loadedPath, <String, Object?>{
        'op': 'concat',
        'parts': List<String>.from(partPaths),
        'outPath': outPath,
        'deleteParts': deleteParts,
      });
      if (raw is int) return raw;
    } catch (_) {}
    return dlConcatFiles(partPaths, outPath, deleteParts: deleteParts);
  }

  /// Non-blocking streaming SHA-256 hex digest off the UI isolate (0 dropped frames).
  Future<String?> dlFileSha256Async(String path) async {
    if (!hasDownloaderAcceleration || path.isEmpty) return null;
    try {
      final raw = await _RustWorkerPool.instance.callUtility(_loadedPath, <String, Object?>{
        'op': 'sha256',
        'path': path,
      });
      if (raw is String && raw.isNotEmpty) return raw;
    } catch (_) {}
    return dlFileSha256(path);
  }

  /// Synchronous native Rust AXB4 `.axb` encryption (HKDF-SHA256 + PBKDF2 + AES-256-GCM).
  Uint8List? axb4Encrypt(
    Uint8List payload, {
    required int flags,
    String email = '',
    String passphrase = '',
  }) {
    final fn = _axb4Encrypt;
    if (!hasAxb4CryptoAcceleration || fn == null || payload.isEmpty) return null;
    final payloadPtr = _malloc(payload.length);
    final emailPtr = _toCString(email);
    final passPtr = _toCString(passphrase);
    final outLenPtr = _malloc(sizeOf<IntPtr>()).cast<IntPtr>();
    try {
      payloadPtr.asTypedList(payload.length).setAll(0, payload);
      outLenPtr.value = 0;
      final outPtr = fn(payloadPtr, payload.length, flags & 0xFF, emailPtr, passPtr, outLenPtr);
      if (outPtr == nullptr) return null;
      final outLen = outLenPtr.value;
      try {
        if (outLen <= 0) return null;
        return Uint8List.fromList(outPtr.asTypedList(outLen));
      } finally {
        _dlFreeBytes(outPtr, outLen);
      }
    } catch (_) {
      return null;
    } finally {
      _free(payloadPtr);
      _free(emailPtr);
      _free(passPtr);
      _free(outLenPtr.cast<Uint8>());
    }
  }

  /// Synchronous native Rust AXB4 `.axb` decryption.
  ({int flags, Uint8List bytes})? axb4Decrypt(
    Uint8List blob, {
    String email = '',
    String passphrase = '',
  }) {
    final fn = _axb4Decrypt;
    if (!hasAxb4CryptoAcceleration || fn == null || blob.length <= 50) return null;
    final blobPtr = _malloc(blob.length);
    final emailPtr = _toCString(email);
    final passPtr = _toCString(passphrase);
    final outFlagsPtr = _malloc(1);
    final outLenPtr = _malloc(sizeOf<IntPtr>()).cast<IntPtr>();
    try {
      blobPtr.asTypedList(blob.length).setAll(0, blob);
      outFlagsPtr.value = 0;
      outLenPtr.value = 0;
      final outPtr = fn(blobPtr, blob.length, emailPtr, passPtr, outFlagsPtr, outLenPtr);
      if (outPtr == nullptr) return null;
      final outFlags = outFlagsPtr.value;
      final outLen = outLenPtr.value;
      try {
        if (outLen <= 0) return null;
        return (flags: outFlags, bytes: Uint8List.fromList(outPtr.asTypedList(outLen)));
      } finally {
        _dlFreeBytes(outPtr, outLen);
      }
    } catch (_) {
      return null;
    } finally {
      _free(blobPtr);
      _free(emailPtr);
      _free(passPtr);
      _free(outFlagsPtr);
      _free(outLenPtr.cast<Uint8>());
    }
  }

  /// Non-blocking native Rust AXB4 encryption on the persistent utility isolate pool.
  Future<Uint8List?> axb4EncryptAsync(
    Uint8List payload, {
    required int flags,
    String email = '',
    String passphrase = '',
  }) async {
    if (!hasAxb4CryptoAcceleration || payload.isEmpty) return null;
    try {
      final raw = await _RustWorkerPool.instance.callUtility(_loadedPath, <String, Object?>{
        'op': 'axb4Encrypt',
        'payload': payload,
        'flags': flags,
        'email': email,
        'passphrase': passphrase,
      });
      if (raw is Uint8List && raw.isNotEmpty) return raw;
    } catch (_) {}
    return null;
  }

  /// Non-blocking native Rust AXB4 decryption on the persistent utility isolate pool.
  Future<({int flags, Uint8List bytes})?> axb4DecryptAsync(
    Uint8List blob, {
    String email = '',
    String passphrase = '',
  }) async {
    if (!hasAxb4CryptoAcceleration || blob.length <= 50) return null;
    try {
      final raw = await _RustWorkerPool.instance.callUtility(_loadedPath, <String, Object?>{
        'op': 'axb4Decrypt',
        'blob': blob,
        'email': email,
        'passphrase': passphrase,
      });
      if (raw is List && raw.length == 2 && raw[0] is int && raw[1] is Uint8List) {
        return (flags: raw[0] as int, bytes: raw[1] as Uint8List);
      }
    } catch (_) {}
    return null;
  }

  /// Single-pass gzip + AXB4 encryption inside the utility worker isolate (1 isolate hop).
  Future<Uint8List?> axb4EncryptJsonAsync(
    String jsonText, {
    required int flags,
    String email = '',
    String passphrase = '',
  }) async {
    if (!hasAxb4CryptoAcceleration || jsonText.isEmpty) return null;
    try {
      final raw = await _RustWorkerPool.instance.callUtility(_loadedPath, <String, Object?>{
        'op': 'axb4EncryptJson',
        'json': jsonText,
        'flags': flags,
        'email': email,
        'passphrase': passphrase,
      });
      if (raw is Uint8List && raw.isNotEmpty) return raw;
    } catch (_) {}
    return null;
  }

  /// Single-pass AXB4 decryption + gunzip + UTF-8 decode inside the utility worker isolate (1 isolate hop).
  Future<String?> axb4DecryptJsonAsync(
    Uint8List blob, {
    String email = '',
    String passphrase = '',
  }) async {
    if (!hasAxb4CryptoAcceleration || blob.length <= 50) return null;
    try {
      final raw = await _RustWorkerPool.instance.callUtility(_loadedPath, <String, Object?>{
        'op': 'axb4DecryptJson',
        'blob': blob,
        'email': email,
        'passphrase': passphrase,
      });
      if (raw is String && raw.isNotEmpty) return raw;
    } catch (_) {}
    return null;
  }

  /// Hardware-accelerated SHA-256 hex digest of a UTF-8 string.
  String? sha256HexString(String input) {
    final fn = _sha256Hex;
    if (!hasCryptoUtilityAcceleration || fn == null) return null;
    final bytes = utf8.encode(input);
    if (bytes.isEmpty) {
      return _consumeRustString(fn(nullptr, 0));
    }
    final ptr = _malloc(bytes.length);
    try {
      ptr.asTypedList(bytes.length).setAll(0, bytes);
      return _consumeRustString(fn(ptr, bytes.length));
    } finally {
      _free(ptr);
    }
  }

  /// Synchronous native RFC 8484 binary DoH resolver with shared Rust TTL cache.
  List<String>? resolveDoh(String endpoint, String host, {int timeoutMs = 5000}) {
    final fn = _dnsResolveDoh;
    if (!hasDohAcceleration || fn == null || endpoint.isEmpty || host.isEmpty) return null;
    final ep = _toCString(endpoint);
    final h = _toCString(host);
    try {
      final raw = _consumeRustString(fn(ep, h, timeoutMs));
      if (raw == null || raw.isEmpty) return null;
      return raw.split(',').map((s) => s.trim()).where((s) => s.isNotEmpty).toList(growable: false);
    } catch (_) {
      return null;
    } finally {
      _free(ep);
      _free(h);
    }
  }

  /// Non-blocking native RFC 8484 binary DoH resolver on the persistent utility isolate pool.
  Future<List<String>?> resolveDohAsync(String endpoint, String host, {int timeoutMs = 5000}) async {
    if (!hasDohAcceleration || endpoint.isEmpty || host.isEmpty) return null;
    try {
      final raw = await _RustWorkerPool.instance.callUtility(_loadedPath, <String, Object?>{
        'op': 'doh',
        'endpoint': endpoint,
        'host': host,
        'timeoutMs': timeoutMs,
      });
      if (raw is List) {
        return raw.whereType<String>().toList(growable: false);
      }
    } catch (_) {}
    return null;
  }

  /// Synchronous native zero-regex Rust subtitle parser (SRT, VTT, ASS/SSA, json3, XML/TTML).
  String? parseSubtitlesJson(String raw) {
    final fn = _subtitleParse;
    if (!hasSubtitleAcceleration || fn == null || raw.isEmpty) return null;
    final p = _toCString(raw);
    try {
      return _consumeRustString(fn(p));
    } catch (_) {
      return null;
    } finally {
      _free(p);
    }
  }

  /// Non-blocking native Rust subtitle parser on the persistent utility isolate pool.
  Future<String?> parseSubtitlesJsonAsync(String raw) async {
    if (!hasSubtitleAcceleration || raw.isEmpty) return null;
    try {
      final out = await _RustWorkerPool.instance.callUtility(_loadedPath, <String, Object?>{
        'op': 'subParse',
        'raw': raw,
      });
      if (out is String && out.isNotEmpty) return out;
    } catch (_) {}
    return null;
  }

  /// Synchronous native zero-regex Rust HLS media playlist parser.
  String? hlsParseMediaJson(String playlistUrl, String body) {
    final fn = _hlsParseMedia;
    if (!hasHlsParserAcceleration || fn == null || playlistUrl.isEmpty || body.isEmpty) return null;
    final u = _toCString(playlistUrl);
    final b = _toCString(body);
    try {
      return _consumeRustString(fn(u, b));
    } catch (_) {
      return null;
    } finally {
      _free(u);
      _free(b);
    }
  }



  // ── Unified Rust AdultFilter Bridge ──────────────────────────────────────

  int adultLoadDomains(String rawText) {
    final fn = _adultLoadDomains;
    if (!hasAdultFilterAcceleration || fn == null || rawText.isEmpty) return 0;
    final p = _toCString(rawText);
    try {
      return fn(p);
    } finally {
      _free(p);
    }
  }

  int adultDomainCount() {
    final fn = _adultDomainCount;
    if (!hasAdultFilterAcceleration || fn == null) return 0;
    return fn();
  }

  void adultSetUserAllowed(String newlineOrCsv) {
    final fn = _adultSetUserAllowed;
    if (!hasAdultFilterAcceleration || fn == null) return;
    final p = _toCString(newlineOrCsv);
    try {
      fn(p);
    } finally {
      _free(p);
    }
  }

  void adultAllowSession(String host) {
    final fn = _adultAllowSession;
    if (!hasAdultFilterAcceleration || fn == null || host.isEmpty) return;
    final p = _toCString(host);
    try {
      fn(p);
    } finally {
      _free(p);
    }
  }

  void adultClearSessionUnlocks() {
    final fn = _adultClearSession;
    if (!hasAdultFilterAcceleration || fn == null) return;
    fn();
  }

  bool adultIsSessionUnlocked(String host) {
    final fn = _adultIsSessionUnlocked;
    if (!hasAdultFilterAcceleration || fn == null || host.isEmpty) return false;
    final p = _toCString(host);
    try {
      return fn(p);
    } finally {
      _free(p);
    }
  }

  bool adultIsListed(String host) {
    final fn = _adultIsListed;
    if (!hasAdultFilterAcceleration || fn == null || host.isEmpty) return false;
    final p = _toCString(host);
    try {
      return fn(p);
    } finally {
      _free(p);
    }
  }

  bool adultIsAllowlisted(String host) {
    final fn = _adultIsAllowlisted;
    if (!hasAdultFilterAcceleration || fn == null || host.isEmpty) return false;
    final p = _toCString(host);
    try {
      return fn(p);
    } finally {
      _free(p);
    }
  }

  bool adultSkipsPageScan(String host) {
    final fn = _adultSkipsPageScan;
    if (!hasAdultFilterAcceleration || fn == null || host.isEmpty) return false;
    final p = _toCString(host);
    try {
      return fn(p);
    } finally {
      _free(p);
    }
  }

  bool adultIsAdultHost(String host) {
    final fn = _adultIsAdultHost;
    if (!hasAdultFilterAcceleration || fn == null || host.isEmpty) return false;
    final p = _toCString(host);
    try {
      return fn(p);
    } finally {
      _free(p);
    }
  }

  bool adultMatchesUrl(String url) {
    final fn = _adultMatchesUrl;
    if (!hasAdultFilterAcceleration || fn == null || url.isEmpty) return false;
    final p = _toCString(url);
    try {
      return fn(p);
    } finally {
      _free(p);
    }
  }

  /// Configures adaptive Rust HTTP worker pool size (8 on low-RAM, 16 balanced, 24 high-tier).
  void configureWorkerPool(int maxHttpWorkers) {
    _RustWorkerPool.instance.configureMaxHttpWorkers(maxHttpWorkers);
  }

  static List<String> _macBundleAndWorkspaceCandidates() {
    final out = <String>[];
    try {
      final exeDir = File(Platform.resolvedExecutable).parent;
      out.add('${exeDir.path}/../Frameworks/libaurex_core.dylib');
      var cur = exeDir;
      for (var i = 0; i < 8; i++) {
        final release =
            '${cur.path}/rust/aurex_core/target/release/libaurex_core.dylib';
        if (File(release).existsSync()) {
          out.add(release);
          break;
        }
        final parent = cur.parent;
        if (parent.path == cur.path) break;
        cur = parent;
      }
    } catch (_) {}
    return out;
  }
}

/// Lazy persistent pool of reusable Dart worker isolates for blocking Rust FFI I/O.
/// Uses idle-aware least-loaded dispatch with adaptive pool sizing (8..24) plus a
/// dedicated 2-isolate utility pool so `concat`/`sha256` never block active HTTP downloads.
class _RustWorkerPool {
  _RustWorkerPool._();
  static final _RustWorkerPool instance = _RustWorkerPool._();

  static const int _hardMaxPoolSize = 24;
  static const int _utilPoolSize = 2;
  int _activePoolSize = 16;

  final List<_RustWorker?> _workers = List<_RustWorker?>.filled(_hardMaxPoolSize, null);
  final List<Future<_RustWorker>?> _spawning = List<Future<_RustWorker>?>.filled(_hardMaxPoolSize, null);
  final List<int> _inFlight = List<int>.filled(_hardMaxPoolSize, 0);
  int _rr = 0;

  final List<_RustWorker?> _utilWorkers = List<_RustWorker?>.filled(_utilPoolSize, null);
  final List<Future<_RustWorker>?> _utilSpawning = List<Future<_RustWorker>?>.filled(_utilPoolSize, null);
  final List<int> _utilInFlight = List<int>.filled(_utilPoolSize, 0);
  int _utilRr = 0;

  void configureMaxHttpWorkers(int maxWorkers) {
    _activePoolSize = maxWorkers.clamp(8, _hardMaxPoolSize);
  }

  int _pickSlot(List<_RustWorker?> workers, List<int> inFlight, int size, bool isUtil) {
    final startRr = isUtil ? _utilRr : _rr;
    // 1. Prefer an already-spawned completely idle worker.
    for (var i = 0; i < size; i++) {
      final idx = (startRr + i) % size;
      if (workers[idx] != null && inFlight[idx] == 0) {
        if (isUtil) {
          _utilRr = (idx + 1) % size;
        } else {
          _rr = (idx + 1) % size;
        }
        return idx;
      }
    }
    // 2. Next prefer an unspawned slot (0 in-flight).
    for (var i = 0; i < size; i++) {
      final idx = (startRr + i) % size;
      if (inFlight[idx] == 0) {
        if (isUtil) {
          _utilRr = (idx + 1) % size;
        } else {
          _rr = (idx + 1) % size;
        }
        return idx;
      }
    }
    // 3. Fallback: pick the least-loaded slot.
    var best = startRr % size;
    var bestLoad = inFlight[best];
    for (var i = 1; i < size; i++) {
      final idx = (startRr + i) % size;
      if (inFlight[idx] < bestLoad) {
        best = idx;
        bestLoad = inFlight[idx];
      }
    }
    if (isUtil) {
      _utilRr = (best + 1) % size;
    } else {
      _rr = (best + 1) % size;
    }
    return best;
  }

  Future<Object?> call(String? libPath, Map<String, Object?> payload) async {
    final slot = _pickSlot(_workers, _inFlight, _activePoolSize, false);
    _inFlight[slot]++;
    try {
      final worker = await _ensureWorker(slot, libPath, _workers, _spawning);
      final reqTimeoutMs = payload['timeoutMs'];
      if (reqTimeoutMs is int && reqTimeoutMs > 0) {
        return await worker
            .send(payload)
            .timeout(Duration(milliseconds: reqTimeoutMs + 4500), onTimeout: () => null);
      }
      return await worker.send(payload);
    } finally {
      if (_inFlight[slot] > 0) _inFlight[slot]--;
    }
  }

  Future<Object?> callUtility(String? libPath, Map<String, Object?> payload) async {
    final slot = _pickSlot(_utilWorkers, _utilInFlight, _utilPoolSize, true);
    _utilInFlight[slot]++;
    try {
      final worker = await _ensureWorker(slot, libPath, _utilWorkers, _utilSpawning);
      return await worker.send(payload);
    } finally {
      if (_utilInFlight[slot] > 0) _utilInFlight[slot]--;
    }
  }

  Future<_RustWorker> _ensureWorker(
    int slot,
    String? libPath,
    List<_RustWorker?> workers,
    List<Future<_RustWorker>?> spawning,
  ) {
    final existing = workers[slot];
    if (existing != null) return Future<_RustWorker>.value(existing);
    final inflight = spawning[slot];
    if (inflight != null) return inflight;
    final fut = _RustWorker.spawn(libPath).then((w) {
      workers[slot] = w;
      spawning[slot] = null;
      return w;
    }, onError: (Object e) {
      spawning[slot] = null;
      throw e;
    });
    spawning[slot] = fut;
    return fut;
  }
}

class _RustWorker {
  final SendPort _sendPort;
  final Map<int, Completer<Object?>> _pending = <int, Completer<Object?>>{};
  int _nextId = 1;

  _RustWorker._(this._sendPort, ReceivePort rx) {
    rx.listen((dynamic msg) {
      if (msg is List && msg.length == 2 && msg[0] is int) {
        final id = msg[0] as int;
        final completer = _pending.remove(id);
        completer?.complete(msg[1]);
      }
    });
  }

  static Future<_RustWorker> spawn(String? libPath) async {
    final readyPort = ReceivePort();
    final responsePort = ReceivePort();
    await Isolate.spawn(
      _rustWorkerEntry,
      <Object?>[readyPort.sendPort, responsePort.sendPort, libPath],
      debugName: 'aurex-rust-worker',
    );
    final sendPort = await readyPort.first as SendPort;
    readyPort.close();
    return _RustWorker._(sendPort, responsePort);
  }

  Future<Object?> send(Map<String, Object?> payload) {
    final id = _nextId++;
    final c = Completer<Object?>();
    _pending[id] = c;
    _sendPort.send(<Object?>[id, payload]);
    return c.future;
  }
}

void _rustWorkerEntry(List<Object?> initArgs) {
  final readyPort = initArgs[0] as SendPort;
  final responsePort = initArgs[1] as SendPort;
  final libPath = initArgs[2] as String?;
  final ffi = AurexRustCoreFfi.instance;
  ffi.init(customLibraryPath: libPath);

  final inbox = ReceivePort();
  readyPort.send(inbox.sendPort);

  inbox.listen((dynamic raw) {
    if (raw is! List || raw.length != 2) return;
    final id = raw[0] as int;
    final req = raw[1] as Map;
    Object? result;
    try {
      switch (req['op']) {
        case 'httpBytes':
          final r = ffi.dlHttpFetchBytes(
            req['url'] as String,
            headers: (req['headers'] as Map).cast<String, String>(),
            timeoutMs: req['timeoutMs'] as int,
            maxBytes: req['maxBytes'] as int,
          );
          result = <Object?>[r.statusCode, r.bytes];
          break;
        case 'httpWriter':
          final r = ffi.dlHttpFetchToWriter(
            req['url'] as String,
            req['handle'] as int,
            req['offset'] as int,
            headers: (req['headers'] as Map).cast<String, String>(),
            maxBytes: req['maxBytes'] as int,
            timeoutMs: req['timeoutMs'] as int,
          );
          result = <Object?>[r.statusCode, r.bytesWritten];
          break;
        case 'httpSegment':
          final r = ffi.dlHttpFetchSegmentToFile(
            req['url'] as String,
            req['outPath'] as String,
            headers: (req['headers'] as Map).cast<String, String>(),
            key: req['key'] as Uint8List?,
            iv: req['iv'] as Uint8List?,
            isFmp4: req['isFmp4'] as bool,
            timeoutMs: req['timeoutMs'] as int,
            maxBytes: req['maxBytes'] as int,
          );
          result = <Object?>[r.statusCode, r.bytesWritten];
          break;
        case 'concat':
          result = ffi.dlConcatFiles(
            (req['parts'] as List).cast<String>(),
            req['outPath'] as String,
            deleteParts: req['deleteParts'] as bool,
          );
          break;
        case 'sha256':
          result = ffi.dlFileSha256(req['path'] as String);
          break;
        case 'axb4Encrypt':
          result = ffi.axb4Encrypt(
            req['payload'] as Uint8List,
            flags: req['flags'] as int,
            email: req['email'] as String,
            passphrase: req['passphrase'] as String,
          );
          break;
        case 'axb4Decrypt':
          final dec = ffi.axb4Decrypt(
            req['blob'] as Uint8List,
            email: req['email'] as String,
            passphrase: req['passphrase'] as String,
          );
          result = dec == null ? null : <Object?>[dec.flags, dec.bytes];
          break;
        case 'axb4EncryptJson':
          final gz = Uint8List.fromList(gzip.encode(utf8.encode(req['json'] as String)));
          result = ffi.axb4Encrypt(
            gz,
            flags: req['flags'] as int,
            email: req['email'] as String,
            passphrase: req['passphrase'] as String,
          );
          break;
        case 'axb4DecryptJson':
          final decJson = ffi.axb4Decrypt(
            req['blob'] as Uint8List,
            email: req['email'] as String,
            passphrase: req['passphrase'] as String,
          );
          if (decJson != null) {
            final isGzip = (decJson.flags & 0x01) != 0;
            result = isGzip
                ? utf8.decode(gzip.decode(decJson.bytes))
                : utf8.decode(decJson.bytes);
          }
          break;
        case 'doh':
          result = ffi.resolveDoh(
            req['endpoint'] as String,
            req['host'] as String,
            timeoutMs: req['timeoutMs'] as int,
          );
          break;
        case 'subParse':
          result = ffi.parseSubtitlesJson(req['raw'] as String);
          break;

      }
    } catch (_) {
      result = null;
    }
    responsePort.send(<Object?>[id, result]);
  });
}
