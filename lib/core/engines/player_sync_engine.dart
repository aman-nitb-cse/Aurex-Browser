import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';
import '../native_bridge.dart';

class PlayerSyncInfo {
  final int posMs;
  final bool playing;
  final bool live;
  final int durationMs;
  final double playbackRate;
  final int videoWidth;
  final int videoHeight;
  final Uint8List? frameBytes;

  const PlayerSyncInfo({
    required this.posMs,
    required this.playing,
    this.live = false,
    this.durationMs = -1,
    this.playbackRate = 1.0,
    this.videoWidth = 0,
    this.videoHeight = 0,
    this.frameBytes,
  });
}

class PlayerSyncEngine {
  static final PlayerSyncEngine instance = PlayerSyncEngine._();
  PlayerSyncEngine._();

  int? _ownerTabId;
  AurexWebViewController? _ownerWeb;
  bool _ownerLive = false;
  bool _ownerPaused = false;
  bool _handoffToMiniPip = false;
  Uint8List? _bridgeFrame;
  int _bridgeAtMs = 0;

  bool get hasOwner => _ownerTabId != null && _ownerWeb != null;
  int? get ownerTabId => _ownerTabId;

  /// Pauses the underlying WebView <video> the moment Aurex Player begins
  /// playback so Online Streaming -> Aurex Player has zero dead-air gap.
  Future<void> pauseOwnerNow() async {
    final web = _ownerWeb;
    if (web == null || _ownerPaused) return;
    _ownerPaused = true;
    try {
      await web
          .evaluateJs(
            r"(function(){try{window.__axSyncLocked=true;function lockV(v){if(!v)return;if(!v.__axSyncGuard){v.__axSyncGuard=function(){try{if(window.__axSyncLocked)v.pause();}catch(e){}};v.addEventListener('play',v.__axSyncGuard,true);}if(!v.paused)v.pause();}if(window.__axSyncedVideo)lockV(window.__axSyncedVideo);function walk(r,d){if(!r||d>3)return;var vs=r.querySelectorAll?r.querySelectorAll('video'):[];for(var i=0;i<vs.length;i++)lockV(vs[i]);if(d<3&&r.querySelectorAll){var all=r.querySelectorAll('*'),seen=0;for(var j=0;j<all.length&&seen<24;j++){if(all[j].shadowRoot){seen++;walk(all[j].shadowRoot,d+1);}}}}walk(document,0);}catch(e){}})();",
          )
          .timeout(const Duration(milliseconds: 220));
    } catch (_) {}
  }

  void setBridgeFrame(Uint8List? bytes) {
    _bridgeFrame = bytes;
    _bridgeAtMs = bytes != null ? DateTime.now().millisecondsSinceEpoch : 0;
  }

  Uint8List? takeBridgeFrame() {
    final b = _bridgeFrame;
    _bridgeFrame = null;
    if (b == null) return null;
    final age = DateTime.now().millisecondsSinceEpoch - _bridgeAtMs;
    return age < 10000 ? b : null;
  }

  void markHandoffToMiniPip(bool active) {
    _handoffToMiniPip = active;
  }

  bool consumeMiniPipHandoff() {
    final v = _handoffToMiniPip;
    _handoffToMiniPip = false;
    return v;
  }

  void clearIfTabClosed(int tabId) {
    if (_ownerTabId == tabId) {
      _ownerTabId = null;
      _ownerWeb = null;
      _ownerLive = false;
      _ownerPaused = false;
      _handoffToMiniPip = false;
      _bridgeFrame = null;
    }
  }

  static String _buildCaptureJs({required bool keep, required bool captureFrame}) {
    final k = keep ? 'true' : 'false';
    final f = captureFrame ? 'true' : 'false';
    return r'''(function(keep,grabFrame){
try{
 function collectVideos(root,depth,out){
  if(!root||depth>3)return;
  var vs=root.querySelectorAll?root.querySelectorAll('video'):[];
  for(var i=0;i<vs.length;i++)out.push(vs[i]);
  if(depth<3&&root.querySelectorAll){
   var all=root.querySelectorAll('*'),seen=0;
   for(var j=0;j<all.length&&seen<24;j++){if(all[j].shadowRoot){seen++;collectVideos(all[j].shadowRoot,depth+1,out);}}
  }
 }
 var list=[];collectVideos(document,0,list);
 var best=null,bestScore=-1;
 for(var i=0;i<list.length;i++){
  var v=list[i];
  if(!v)continue;
  var sc=0;
  if(!v.paused&&!v.ended)sc+=120;
  if((v.videoWidth||0)>=120)sc+=40;
  if(v.readyState>=2)sc+=30;
  if(isFinite(v.currentTime)&&v.currentTime>0.2)sc+=15;
  var r=v.getBoundingClientRect?v.getBoundingClientRect():null;
  if(r&&r.width>=120&&r.height>=80)sc+=25;
  if(sc>bestScore){bestScore=sc;best=v;}
 }
 if(!best)return JSON.stringify({ok:false});
 var playing=!best.paused&&!best.ended;
 var dur=(isFinite(best.duration)&&best.duration>0)?best.duration:-1;
 var live=(!isFinite(best.duration)&&best.readyState>=1);
 var ct=isFinite(best.currentTime)?best.currentTime:-1;
 var rate=isFinite(best.playbackRate)?best.playbackRate:1;
 var frame='';
 if(grabFrame&&(best.videoWidth||0)>=64&&(best.videoHeight||0)>=64){
  try{
   var maxW=480;
   var scale=best.videoWidth>maxW?(maxW/best.videoWidth):1;
   var cw=Math.max(64,Math.round(best.videoWidth*scale));
   var ch=Math.max(36,Math.round(best.videoHeight*scale));
   var c=document.createElement('canvas');c.width=cw;c.height=ch;
   var ctx=c.getContext('2d');
   if(ctx){ctx.drawImage(best,0,0,cw,ch);frame=c.toDataURL('image/jpeg',0.62)||'';}
  }catch(e){frame='';}
 }
 window.__axSyncedVideo=best;
 if(!keep){
  window.__axSyncLocked=true;
  if(!best.__axSyncGuard){
   best.__axSyncGuard=function(){
    try{if(window.__axSyncLocked&&window.__axSyncedVideo===best){best.pause();}}catch(e){}
   };
   best.addEventListener('play',best.__axSyncGuard,true);
  }
  try{best.pause();}catch(e){}
 }
 return JSON.stringify({ok:true,t:ct,d:dur,playing:playing,live:live,rate:rate,w:best.videoWidth||0,h:best.videoHeight||0,f:frame});
}catch(e){return JSON.stringify({ok:false});}
})(''' + '$k,$f)';
  }

  static String _buildReleaseJs({required double sec, required bool resumePlaying}) {
    final sStr = sec >= 0 ? sec.toStringAsFixed(3) : '-1';
    final rStr = resumePlaying ? 'true' : 'false';
    return r'''(function(sec,shouldPlay){
try{
 window.__axSyncLocked=false;
 function collectVideos(root,depth,out){
  if(!root||depth>3)return;
  var vs=root.querySelectorAll?root.querySelectorAll('video'):[];
  for(var i=0;i<vs.length;i++)out.push(vs[i]);
  if(depth<3&&root.querySelectorAll){
   var all=root.querySelectorAll('*'),seen=0;
   for(var j=0;j<all.length&&seen<24;j++){if(all[j].shadowRoot){seen++;collectVideos(all[j].shadowRoot,depth+1,out);}}
  }
 }
 var v=window.__axSyncedVideo||null;
 if(!v||!v.isConnected){
  var list=[];collectVideos(document,0,list);
  v=list.length?list[0]:null;
 }
 if(!v)return '0';
 if(v.__axSyncGuard){
  try{v.removeEventListener('play',v.__axSyncGuard,true);}catch(e){}
  v.__axSyncGuard=null;
 }
 window.__axSyncedVideo=null;
 if(sec>=0&&isFinite(sec)){
  try{
   var mp=document.getElementById('movie_player');
   if(mp&&typeof mp.seekTo==='function'){mp.seekTo(sec,true);}
   else{v.currentTime=sec;}
  }catch(e){try{v.currentTime=sec;}catch(_){}}
 }
 if(shouldPlay){
  try{
   var p=v.play();
   if(p&&typeof p.catch==='function')p.catch(function(){});
  }catch(e){}
  setTimeout(function(){
   try{if(v.isConnected&&v.paused&&!window.__axSyncLocked){var p2=v.play();if(p2&&p2.catch)p2.catch(function(){});}}catch(e){}
  },180);
 }else{
  try{v.pause();}catch(e){}
 }
 return '1';
}catch(e){return '0';}
})(''' + '$sStr,$rStr)';
  }

  Uint8List? _decodeDataUrl(String raw) {
    final idx = raw.indexOf('base64,');
    if (idx < 0) return null;
    try {
      final b64 = raw.substring(idx + 7);
      if (b64.length < 32 || b64.length > 240000) return null;
      return base64Decode(b64);
    } catch (_) {
      return null;
    }
  }

  Future<PlayerSyncInfo?> capture({
    required int tabId,
    required AurexWebViewController? web,
    bool keep = false,
    bool captureFrame = true,
  }) async {
    if (web == null) return null;
    try {
      final raw = await web
          .evaluateJs(_buildCaptureJs(keep: keep, captureFrame: captureFrame))
          .timeout(const Duration(milliseconds: 520));
      if (raw.isEmpty || raw == 'null' || raw == '""') return null;
      dynamic decoded = jsonDecode(raw);
      if (decoded is String) {
        if (decoded.isEmpty) return null;
        decoded = jsonDecode(decoded);
      }
      if (decoded is! Map || decoded['ok'] != true) return null;

      final tSec = (decoded['t'] as num?)?.toDouble() ?? -1.0;
      final dSec = (decoded['d'] as num?)?.toDouble() ?? -1.0;
      final playing = decoded['playing'] == true;
      final live = decoded['live'] == true;
      final rate = ((decoded['rate'] as num?)?.toDouble() ?? 1.0).clamp(0.25, 3.0);
      final vw = (decoded['w'] as num?)?.toInt() ?? 0;
      final vh = (decoded['h'] as num?)?.toInt() ?? 0;
      final frameRaw = (decoded['f'] as String?) ?? '';
      final frame = captureFrame && frameRaw.isNotEmpty ? _decodeDataUrl(frameRaw) : null;

      _ownerTabId = tabId;
      _ownerWeb = web;
      _ownerLive = live;
      _ownerPaused = !keep;
      _handoffToMiniPip = false;
      setBridgeFrame(frame);

      return PlayerSyncInfo(
        posMs: tSec >= 0 ? (tSec * 1000.0).round() : -1,
        playing: playing,
        live: live,
        durationMs: dSec > 0 ? (dSec * 1000.0).round() : -1,
        playbackRate: rate,
        videoWidth: vw,
        videoHeight: vh,
        frameBytes: frame,
      );
    } catch (_) {
      return null;
    }
  }

  Future<void> release({
    required int posMs,
    required bool resumePlaying,
    bool seek = true,
  }) async {
    final web = _ownerWeb;
    final live = _ownerLive;
    _ownerTabId = null;
    _ownerWeb = null;
    _ownerLive = false;
    _ownerPaused = false;
    _handoffToMiniPip = false;
    _bridgeFrame = null;
    if (web == null) return;
    final targetSec = (seek && !live && posMs >= 0) ? (posMs / 1000.0) : -1.0;
    try {
      await web
          .evaluateJs(_buildReleaseJs(sec: targetSec, resumePlaying: resumePlaying))
          .timeout(const Duration(milliseconds: 450));
    } catch (_) {}
  }
}
