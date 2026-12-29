import 'dart:async';
import 'dart:convert';
import 'package:flutter/foundation.dart';
import '../native_bridge.dart';
import 'perf_tools.dart';

class WebVideoInfo {
  final bool hasVideo;
  final bool playing;
  final bool ended;
  final bool buffering;
  final double time;
  final double dur;
  final double rate;
  final bool muted;
  final String fit;
  final int w;
  final int h;
  final String title;
  final bool inAd;
  final bool hasFrame;
  final bool hasNext;
  final bool hasPrev;
  final bool hasAudio;
  final bool audioOnly;

  const WebVideoInfo({
    this.hasVideo = false,
    this.playing = false,
    this.ended = false,
    this.buffering = false,
    this.time = 0.0,
    this.dur = 0.0,
    this.rate = 1.0,
    this.muted = false,
    this.fit = 'contain',
    this.w = 0,
    this.h = 0,
    this.title = '',
    this.inAd = false,
    this.hasFrame = false,
    this.hasNext = false,
    this.hasPrev = false,
    this.hasAudio = true,
    this.audioOnly = false,
  });

  static const empty = WebVideoInfo();

  static bool _truthy(dynamic v) => v == true || v == 1 || v == '1';

  factory WebVideoInfo.fromMap(Map<String, dynamic> m) {
    final t = (m['t'] ?? m['time'] ?? m['currentTime'] ?? 0);
    final d = (m['d'] ?? m['dur'] ?? m['duration'] ?? 0);
    final r = (m['r'] ?? m['rate'] ?? m['playbackRate'] ?? 1.0);
    final paused = m['paused'];
    final playingRaw = m['playing'] ?? m['p'];
    final rawPlaying = playingRaw != null
        ? _truthy(playingRaw)
        : (paused is bool ? !paused : false);
    final timeVal = (t is num && t.isFinite) ? t.toDouble().clamp(0.0, 1e9) : 0.0;
    final durVal = (d is num && d.isFinite && d > 0) ? d.toDouble() : 0.0;
    final rawEnded = _truthy(m['e'] ?? m['ended']);
    final isEnded = rawEnded || (!rawPlaying && durVal > 0.5 && timeVal >= durVal - 0.25);
    final isPlaying = rawPlaying && !isEnded;
    final w = ((m['w'] ?? m['vw'] ?? m['videoWidth'] ?? 0) as num).toInt();
    final h = ((m['h'] ?? m['vh'] ?? m['videoHeight'] ?? 0) as num).toInt();
    final ready = ((m['rs'] ?? m['readyState'] ?? 2) as num).toInt();
    final hasV = _truthy(m['ok']) ||
        _truthy(m['has']) ||
        _truthy(m['hasVideo']) ||
        w > 0 ||
        (d is num && d > 0) ||
        (t is num && t > 0);
    final fitVal = (m['fit'] ?? m['f'])?.toString() ?? 'contain';
    return WebVideoInfo(
      hasVideo: hasV,
      playing: isPlaying,
      ended: isEnded,
      buffering: _truthy(m['b'] ?? m['buffering']) && !isEnded,
      time: timeVal,
      dur: durVal,
      rate: (r is num && r.isFinite && r > 0) ? r.toDouble().clamp(0.25, 4.0) : 1.0,
      muted: _truthy(m['m'] ?? m['muted']),
      fit: fitVal,
      w: w,
      h: h,
      title: ((m['title'] ?? m['ti']) as String? ?? '').trim(),
      inAd: _truthy(m['ad'] ?? m['inAd']),
      hasFrame: _truthy(m['frame'] ?? m['hasFrame']) || (ready >= 2 && w > 0) || (t is num && t > 0),
      hasNext: _truthy(m['next'] ?? m['hasNext'] ?? m['nx']),
      hasPrev: _truthy(m['prev'] ?? m['hasPrev'] ?? m['pv']),
      hasAudio: (m['audio'] ?? m['hasAudio']) != false && (m['audio'] ?? m['hasAudio']) != 0,
      audioOnly: _truthy(m['audioOnly'] ?? m['ao']),
    );
  }
}

class WebQualityOption {
  final String id;
  final String label;
  final int height;
  final bool active;

  const WebQualityOption({
    required this.id,
    required this.label,
    this.height = 0,
    this.active = false,
  });
}

class WebCaptionOption {
  final String id;
  final String label;
  final String lang;
  final bool active;

  const WebCaptionOption({
    required this.id,
    required this.label,
    this.lang = '',
    this.active = false,
  });
}

class WebAudioOption {
  final String id;
  final String label;
  final bool active;

  const WebAudioOption({
    required this.id,
    required this.label,
    this.active = false,
  });
}

/// Live JS bridge between Flutter HUD and `window.__lqPip` inside the active
/// `AurexWebView`. Zero WebView reload, zero second ExoPlayer decoder.
class WebVideoAdapter extends ChangeNotifier {
  final AurexWebViewController web;
  Timer? _pollTimer;
  bool _polling = false;
  bool _disposed = false;
  bool _inPlayerMode = false;
  WebVideoInfo _info = WebVideoInfo.empty;

  WebVideoAdapter(this.web);

  WebVideoInfo get info => _info;
  bool get inPlayerMode => _inPlayerMode;

  static dynamic _decodeJsResult(String? raw) {
    if (raw == null) return null;
    dynamic cur = raw.trim();
    if (cur == '' || cur == 'null' || cur == 'undefined') return null;
    for (var depth = 0; depth < 3; depth++) {
      if (cur is! String) return cur;
      final s = cur.trim();
      if (s.isEmpty || s == 'null' || s == 'undefined') return null;
      try {
        final next = jsonDecode(s);
        if (next == cur) return cur;
        cur = next;
      } catch (_) {
        return cur;
      }
    }
    return cur;
  }

  Future<bool> enterPlayer({bool keepPlaying = true}) async {
    _inPlayerMode = true;
    await web.setActive();
    final res = await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.enter){var ok=!!window.__lqPip.enter(true);if(${keepPlaying ? 'true' : 'false'}&&window.__lqPip.setPlay){var raw=window.__lqPip.info?window.__lqPip.info():null;var inf=(typeof raw==="string"&&raw.length>2)?JSON.parse(raw):raw;if(inf&&(inf.p===0||inf.paused))window.__lqPip.setPlay(true);}return ok;}return false;}catch(e){return false;}})()',
    );
    final ok = res == 'true';
    if (!ok) {
      for (final delayMs in const [180, 520]) {
        Future<void>.delayed(Duration(milliseconds: delayMs), () {
          if (_disposed || !_inPlayerMode) return;
          unawaited(web.pipCommand(
            '(function(){try{if(window.__lqPip&&window.__lqPip.enter&&(!window.__lqPipOn||!document.getElementById("__lqPipStyle"))){window.__lqPip.enter(${keepPlaying ? 'true' : 'false'});}}catch(e){}})()',
          ));
        });
      }
    }
    await pollOnce();
    startPolling();
    return ok;
  }

  Future<void> exitPlayer() async {
    _inPlayerMode = false;
    stopPolling();
    await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.exit)window.__lqPip.exit();}catch(e){}})()',
    );
  }

  /// Waits for a real readiness signal from the WebView before revealing the
  /// inline player: `window.__lqPipOn` is active, `__lqPipStyle` is mounted in
  /// the DOM (isolating the video from the rest of the web page), and the video
  /// has a decoded frame ready (`hasFrame && !inAd`) after a compositor rAF.
  /// Returns `true` on real readiness or `false` on safety-timeout fallback.
  Future<bool> waitUntilVideoIsolatedAndReady({
    Duration timeout = const Duration(milliseconds: 900),
  }) async {
    if (_disposed || !_inPlayerMode) return false;
    final sw = Stopwatch()..start();
    while (!_disposed && _inPlayerMode && sw.elapsed < timeout) {
      final probe = await web.pipCommand(
        '(function(){try{'
        'if(window.__lqPip&&window.__lqPip.enter&&(!window.__lqPipOn||!document.getElementById("__lqPipStyle"))){window.__lqPip.enter(false);}'
        'var iso=!!(window.__lqPipOn&&document.getElementById("__lqPipStyle"));'
        'var v=document.querySelector("video");'
        'var hasF=!!(v&&v.readyState>=2&&(v.videoWidth>0||v.currentTime>0));'
        'return (iso&&hasF)?"1":"0";'
        '}catch(e){return "0";}})()',
      );
      if (_disposed || !_inPlayerMode) return false;
      final isolatedAndHasFrame = probe == '1' || probe == '"1"';
      if (isolatedAndHasFrame && !_info.inAd) {
        return true;
      }
      final completer = Completer<void>();
      void onTick() {
        if (!completer.isCompleted) completer.complete();
      }
      addListener(onTick);
      final remaining = timeout - sw.elapsed;
      final stepMs = remaining.inMilliseconds.clamp(16, 48);
      final timer = Timer(Duration(milliseconds: stepMs), () {
        if (!completer.isCompleted) completer.complete();
      });
      try {
        await completer.future;
      } finally {
        timer.cancel();
        removeListener(onTick);
      }
    }
    return false;
  }

  void startPolling() {
    _pollTimer?.cancel();
    _pollTimer = null;
    _scheduleNextPoll(immediate: true);
  }

  void _scheduleNextPoll({bool immediate = false}) {
    _pollTimer?.cancel();
    if (_disposed || !_inPlayerMode) {
      _pollTimer = null;
      return;
    }
    final delayMs = immediate
        ? 60
        : (!_info.playing
            ? 1100
            : (AurexPerfTier.instance.lightGpu ? 450 : 300));
    _pollTimer = Timer(Duration(milliseconds: delayMs), () async {
      await pollOnce();
      _scheduleNextPoll();
    });
  }

  void stopPolling() {
    _pollTimer?.cancel();
    _pollTimer = null;
  }

  static bool _sameInfo(WebVideoInfo a, WebVideoInfo b) =>
      a.hasVideo == b.hasVideo &&
      a.playing == b.playing &&
      a.ended == b.ended &&
      a.buffering == b.buffering &&
      (a.time - b.time).abs() < 0.08 &&
      (a.dur - b.dur).abs() < 0.08 &&
      a.rate == b.rate &&
      a.muted == b.muted &&
      a.fit == b.fit &&
      a.w == b.w &&
      a.h == b.h &&
      a.title == b.title &&
      a.inAd == b.inAd &&
      a.hasFrame == b.hasFrame &&
      a.hasNext == b.hasNext &&
      a.hasPrev == b.hasPrev &&
      a.hasAudio == b.hasAudio &&
      a.audioOnly == b.audioOnly;

  Future<void> pollOnce() async {
    if (_disposed || _polling) return;
    _polling = true;
    try {
      final raw = await web.pipCommand(
        '(function(){try{if(${_inPlayerMode ? 'true' : 'false'}&&window.__lqPip&&window.__lqPip.enter&&(!window.__lqPipOn||!document.getElementById("__lqPipStyle"))){window.__lqPip.enter(false);}if(window.__lqPip&&window.__lqPip.info){var o=window.__lqPip.info();if(typeof o==="string"&&o.length>2)return o;if(o&&typeof o==="object")return JSON.stringify(o);}var v=document.querySelector("video");if(!v)return JSON.stringify({ok:false});var d=isFinite(v.duration)?v.duration:0;var e=!!(v.ended||(d>0&&v.paused&&v.currentTime>=d-0.25));return JSON.stringify({ok:true,p:(!v.paused&&!e)?1:0,e:e?1:0,t:v.currentTime||0,d:d,r:v.playbackRate||1,m:v.muted?1:0,w:v.videoWidth||0,h:v.videoHeight||0,rs:v.readyState||0,title:document.title||""});}catch(e){return "";}})()',
      );
      final decoded = _decodeJsResult(raw);
      if (decoded is Map<String, dynamic>) {
        final next = WebVideoInfo.fromMap(decoded);
        if (!_sameInfo(_info, next)) {
          _info = next;
          if (!_disposed) notifyListeners();
        }
      }
    } finally {
      _polling = false;
    }
  }

  Future<void> setPlay(bool play) async {
    final replaying = play && _info.ended;
    await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.setPlay){window.__lqPip.setPlay(${play ? 'true' : 'false'});return;}var v=document.querySelector("video");if(v){${play ? 'if(v.ended||(isFinite(v.duration)&&v.duration>0&&v.currentTime>=v.duration-0.35)){try{v.currentTime=0;}catch(e0){}}v.play()' : 'v.pause()'};}}catch(e){}})()',
    );
    _info = WebVideoInfo(
      hasVideo: _info.hasVideo,
      playing: play,
      ended: play ? false : _info.ended,
      buffering: _info.buffering,
      time: replaying ? 0.0 : _info.time,
      dur: _info.dur,
      rate: _info.rate,
      muted: _info.muted,
      fit: _info.fit,
      w: _info.w,
      h: _info.h,
      title: _info.title,
      inAd: _info.inAd,
      hasFrame: _info.hasFrame,
      hasNext: _info.hasNext,
      hasPrev: _info.hasPrev,
      hasAudio: _info.hasAudio,
      audioOnly: _info.audioOnly,
    );
    if (!_disposed) notifyListeners();
    if (replaying) {
      Future<void>.delayed(const Duration(milliseconds: 220), () {
        if (!_disposed) unawaited(pollOnce());
      });
    }
  }

  Future<void> togglePlay() => setPlay(!_info.playing);

  Future<void> seekAbs(double seconds) async {
    final target = _info.dur > 0 ? seconds.clamp(0.0, _info.dur) : seconds.clamp(0.0, 1e9);
    await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.seekAbs){window.__lqPip.seekAbs(${target.toStringAsFixed(2)});return;}var v=document.querySelector("video");if(v)v.currentTime=${target.toStringAsFixed(2)};}catch(e){}})()',
    );
    _info = WebVideoInfo(
      hasVideo: _info.hasVideo,
      playing: _info.playing,
      ended: _info.dur > 0.5 && target >= _info.dur - 0.25 ? _info.ended : false,
      buffering: _info.buffering,
      time: target,
      dur: _info.dur,
      rate: _info.rate,
      muted: _info.muted,
      fit: _info.fit,
      w: _info.w,
      h: _info.h,
      title: _info.title,
      inAd: _info.inAd,
      hasFrame: _info.hasFrame,
      hasNext: _info.hasNext,
      hasPrev: _info.hasPrev,
      hasAudio: _info.hasAudio,
      audioOnly: _info.audioOnly,
    );
    if (!_disposed) notifyListeners();
  }

  Future<void> seekBy(double deltaSec) => seekAbs(_info.time + deltaSec);

  Future<void> setRate(double rate) async {
    final r = rate.clamp(0.25, 3.0);
    await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.rate){window.__lqPip.rate(${r.toStringAsFixed(2)});return;}var v=document.querySelector("video");if(v)v.playbackRate=${r.toStringAsFixed(2)};}catch(e){}})()',
    );
    await pollOnce();
  }

  Future<void> setMute(bool muted) async {
    await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.mute){window.__lqPip.mute(${muted ? 'true' : 'false'});return;}var v=document.querySelector("video");if(v)v.muted=${muted ? 'true' : 'false'};}catch(e){}})()',
    );
    await pollOnce();
  }

  Future<void> toggleMute() => setMute(!_info.muted);

  Future<void> setFit(String fit) async {
    final safe = (fit == 'cover' || fit == 'fill') ? fit : 'contain';
    await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.fit){window.__lqPip.fit("$safe");}}catch(e){}})()',
    );
    await pollOnce();
  }

  Future<void> cycleFit() {
    final next = switch (_info.fit) {
      'contain' => 'cover',
      'cover' => 'fill',
      _ => 'contain',
    };
    return setFit(next);
  }

  Future<void> nextTrack() async {
    await web.pipCommand('(function(){try{if(window.__lqPip&&window.__lqPip.nextTrack)window.__lqPip.nextTrack();}catch(e){}})()');
  }

  Future<void> prevTrack() async {
    await web.pipCommand('(function(){try{if(window.__lqPip&&window.__lqPip.prevTrack)window.__lqPip.prevTrack();}catch(e){}})()');
  }

  Future<void> toggleAudioOnly() async {
    await web.pipCommand('(function(){try{if(window.__lqPip&&window.__lqPip.toggleAudio)window.__lqPip.toggleAudio();}catch(e){}})()');
    await pollOnce();
  }

  Future<void> revive() async {
    await web.pipCommand('(function(){try{if(window.__lqPip&&window.__lqPip.revive)window.__lqPip.revive();}catch(e){}})()');
  }

  Future<List<WebQualityOption>> loadQualities() async {
    final raw = await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.qualities){var q=window.__lqPip.qualities();return typeof q==="string"?q:JSON.stringify(q||[]);}}catch(e){}return "[]";})()',
    );
    final decoded = _decodeJsResult(raw);
    final List items = decoded is List
        ? decoded
        : (decoded is Map && decoded['l'] is List ? decoded['l'] as List : const []);
    final currentId = decoded is Map ? (decoded['c'] ?? '').toString() : '';
    final out = <WebQualityOption>[];
    for (final item in items) {
      if (item is Map) {
        final id = (item['i'] ?? item['id'] ?? item['q'] ?? item['value'] ?? '').toString();
        final h = ((item['h'] ?? item['height'] ?? 0) as num?)?.toInt() ?? 0;
        final label = (item['label'] ?? item['name'] ?? (h > 0 ? '${h}p' : id)).toString();
        final active = item['active'] == true || item['sel'] == true || (currentId.isNotEmpty && id == currentId);
        if (label.isNotEmpty) {
          out.add(WebQualityOption(id: id, label: label, height: h, active: active));
        }
      } else if (item is String && item.isNotEmpty) {
        out.add(WebQualityOption(id: item, label: item));
      }
    }
    return out;
  }

  Future<void> setQuality(String id) async {
    final enc = jsonEncode(id);
    await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.setQuality)window.__lqPip.setQuality($enc);}catch(e){}})()',
    );
  }

  Future<List<WebCaptionOption>> loadCaptions() async {
    final raw = await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.captions){var c=window.__lqPip.captions();return typeof c==="string"?c:JSON.stringify(c||[]);}}catch(e){}return "[]";})()',
    );
    final decoded = _decodeJsResult(raw);
    final List items = decoded is List
        ? decoded
        : (decoded is Map && decoded['l'] is List ? decoded['l'] as List : const []);
    final currentId = decoded is Map ? (decoded['c'] ?? '').toString() : '';
    final out = <WebCaptionOption>[];
    for (final item in items) {
      if (item is Map) {
        final id = (item['i'] ?? item['id'] ?? item['code'] ?? item['lang'] ?? '').toString();
        final label = (item['l'] ?? item['label'] ?? item['name'] ?? id).toString();
        final lang = (item['lang'] ?? item['code'] ?? '').toString();
        final active = item['active'] == true || item['sel'] == true || (currentId.isNotEmpty && id == currentId);
        if (label.isNotEmpty) {
          out.add(WebCaptionOption(id: id, label: label, lang: lang, active: active));
        }
      }
    }
    return out;
  }

  Future<void> setCaption(String id) async {
    final enc = jsonEncode(id);
    await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.setCaption)window.__lqPip.setCaption($enc);if(window.__lqPip&&window.__lqPip.syncYtCaption)window.__lqPip.syncYtCaption();}catch(e){}})()',
    );
  }

  Future<List<WebAudioOption>> loadAudioTracks() async {
    final raw = await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.audioTracks){var a=window.__lqPip.audioTracks();return typeof a==="string"?a:JSON.stringify(a||[]);}}catch(e){}return "[]";})()',
    );
    final decoded = _decodeJsResult(raw);
    final List items = decoded is List
        ? decoded
        : (decoded is Map && decoded['l'] is List ? decoded['l'] as List : const []);
    final curIdx = decoded is Map ? ((decoded['c'] as num?)?.toInt() ?? -1) : -1;
    final out = <WebAudioOption>[];
    for (var i = 0; i < items.length; i++) {
      final item = items[i];
      if (item is Map) {
        final id = (item['i'] ?? item['id'] ?? item['idx'] ?? i).toString();
        final label = (item['l'] ?? item['label'] ?? item['name'] ?? id).toString();
        final active = item['active'] == true || item['sel'] == true || i == curIdx;
        if (label.isNotEmpty) {
          out.add(WebAudioOption(id: id, label: label, active: active));
        }
      } else if (item is String && item.isNotEmpty) {
        out.add(WebAudioOption(id: '$i', label: item, active: i == curIdx));
      }
    }
    return out;
  }

  Future<void> setAudioTrack(String id) async {
    final enc = jsonEncode(id);
    await web.pipCommand(
      '(function(){try{if(window.__lqPip&&window.__lqPip.setAudioTrack)window.__lqPip.setAudioTrack($enc);}catch(e){}})()',
    );
  }

  @override
  void dispose() {
    _disposed = true;
    stopPolling();
    super.dispose();
  }
}
