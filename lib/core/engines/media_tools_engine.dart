import 'dart:math' as math;
import 'package:shared_preferences/shared_preferences.dart';
import '../aurex_prefs.dart';
import 'device_caps.dart';

/// Pure-Dart port of Kotlin `MediaTools.kt` & `MediaVisibility.kt`:
/// Unified resolution naming (8K/4K/2K/1080p..144p), HDR height flags,
/// YouTube thumbnail resolver, page auto-quality JS injection, and Gallery visibility preference.
class MediaToolsEngine {
  static const Set<String> videoExts = {'mp4', 'mkv', 'webm', 'mov', 'avi', '3gp', 'm4v', 'ts'};
  static const Set<String> audioExts = {'mp3', 'm4a', 'aac', 'ogg', 'oga', 'flac', 'wav', 'opus', 'wma', 'amr'};

  static const int maxShortSide = 2160;
  static const int hdrFlag = 100000;
  static const int bestQuality = 9999;

  static final RegExp _qualityTokenRe = RegExp(r'(?<![0-9A-Za-z])(\d{3,4})p\d{0,3}(?![0-9A-Za-z])');
  static final RegExp _quadHdRe = RegExp(r'\bQuad\s*HD\b', caseSensitive: false);
  static final RegExp _fhdRe = RegExp(r'\bFHD\b', caseSensitive: false);
  static final RegExp _hdRe = RegExp(r'\bHD\b', caseSensitive: false);
  static final RegExp _ytIdRe = RegExp(
    r'(?:[?&]v=|youtu\.be/|/shorts/|/embed/|/live/|/v/)([A-Za-z0-9_-]{11})',
    caseSensitive: false,
  );

  static String _extOf(String pathOrName) {
    final clean = pathOrName.split('?').first.split('#').first;
    final dot = clean.lastIndexOf('.');
    if (dot < 0 || dot >= clean.length - 1) return '';
    return clean.substring(dot + 1).toLowerCase();
  }

  static bool isVideoPath(String pathOrName) => videoExts.contains(_extOf(pathOrName));
  static bool isAudioPath(String pathOrName) => audioExts.contains(_extOf(pathOrName));
  static bool isPlayablePath(String pathOrName) => isVideoPath(pathOrName) || isAudioPath(pathOrName);

  static int hdrOf(int height) => height + hdrFlag;
  static bool isHdr(int height) => height >= hdrFlag;
  static int plainHeight(int height) => height > 0 ? (height % hdrFlag) : 0;

  static bool tooSharp(int width, int height) {
    if (width > 0 && height > 0) return math.min(width, height) > maxShortSide;
    return math.max(width, height) > 4096;
  }

  static String qualityLabel(int width, int height) {
    if (width <= 0 && height <= 0) return '';
    final longSide = math.max(width, height);
    final shortSide = math.max(1, math.min(width, height));
    if (longSide >= 7600 || shortSide >= 4300) return '8K';
    if (longSide >= 3800 || shortSide >= 2140) return '4K';
    if (longSide >= 2500 || shortSide >= 1420) return '2K';
    if (longSide >= 1860 || shortSide >= 1060) return '1080p';
    if (longSide >= 1240 || shortSide >= 700) return '720p';
    if (longSide >= 820 || shortSide >= 460) return '480p';
    if (longSide >= 620 || shortSide >= 350) return '360p';
    if (longSide >= 410 || shortSide >= 230) return '240p';
    if (shortSide >= 144) return '${shortSide}p';
    return '';
  }

  static String heightText(int h) {
    if (h <= 0) return '';
    if (h >= 4320) return '8K';
    if (h >= 2160) return '4K';
    if (h >= 1440) return '2K';
    return '${h}p';
  }

  static String labelForHeight(int h0) {
    final h = plainHeight(h0);
    final base = heightText(h);
    if (isHdr(h0) && base.isNotEmpty) return '$base HDR';
    return base;
  }

  static String playerText(String label) {
    var t = label.replaceAllMapped(_qualityTokenRe, (m) {
      final h = int.tryParse(m.group(1) ?? '');
      return h == null ? m.group(0)! : heightText(h);
    });
    t = t.replaceAll(_quadHdRe, '2K');
    t = t.replaceAll(_fhdRe, '1080p');
    t = t.replaceAll(_hdRe, '720p');
    return t;
  }

  static String qualityPresetLabel(int height) {
    if (height == bestQuality) return 'Best';
    if (height <= 0) return 'Auto';
    return labelForHeight(height);
  }

  static bool supportsHeightOnDevice(int height) => DeviceCaps.supportsHeight(plainHeight(height));

  static String? ytThumbIdOf(String? url) {
    if (url == null || url.isEmpty) return null;
    final low = url.toLowerCase();
    if (!low.contains('youtube.com') && !low.contains('youtu.be') && !low.contains('youtube-nocookie.com')) {
      return null;
    }
    return _ytIdRe.firstMatch(url)?.group(1);
  }

  static List<String> ytThumbCandidates(String videoId) => [
        'https://i.ytimg.com/vi/$videoId/maxresdefault.jpg',
        'https://i.ytimg.com/vi/$videoId/sddefault.jpg',
        'https://i.ytimg.com/vi/$videoId/hqdefault.jpg',
      ];

  /// Exact port of Kotlin `SiteQualityPrefs.pageAutoQualityScript`:
  /// Applies remembered per-site or global quality on YouTube & JWPlayer without fighting manual picks.
  static String pageAutoQualityScript(int wantHeight, {bool forceReset = false}) {
    final want = wantHeight < 0 ? 0 : wantHeight;
    final bestFlag = want == bestQuality ? 'true' : 'false';
    final resetFlag = forceReset ? 'true' : 'false';
    return '''(function(){try{
var W=$want,BEST=$bestFlag,RST=$resetFlag;
window.__axPrefQ=W;
window.__axPrefBest=BEST;
if(RST){window.__axAutoQKey='';window.__axAutoQManualKey='';window.__axAutoQTries=0;}
var YQH={highres:4320,hd2160:2160,hd1440:1440,hd1080:1080,hd720:720,large:480,medium:360,small:240,tiny:144};
function keyNow(){
 try{
  var h=location.href||'';
  var m=h.match(/(?:[?&]v=|\\/shorts\\/|\\/live\\/)([A-Za-z0-9_-]{11})/);
  return m?('yt:'+m[1]):h.split('#')[0];
 }catch(e){return '';}
}
function pickTarget(items,want,isBest){
 if(!items||!items.length)return null;
 items.sort(function(a,b){return b.h-a.h;});
 if(isBest){
  for(var i=0;i<items.length;i++){if(items[i].h<=2160)return items[i];}
  return items[0];
 }
 for(var i=0;i<items.length;i++){if(items[i].h===want)return items[i];}
 for(var i=0;i<items.length;i++){if(items[i].h>0&&items[i].h<=want)return items[i];}
 return items[items.length-1];
}
function applyOnce(forceNow){
 try{
  var k=keyNow();
  if(!k)return false;
  if(!forceNow&&window.__axAutoQManualKey===k)return true;
  if(window.__axAutoQKey!==k){window.__axAutoQKey=k;window.__axAutoQTries=0;}
  var want=window.__axPrefQ|0,isBest=!!window.__axPrefBest;
  var mp=document.getElementById('movie_player');
  if(!mp){var ps=document.querySelectorAll('.html5-video-player');if(ps.length)mp=ps[0];}
  if(mp&&mp.getAvailableQualityLevels&&mp.setPlaybackQuality){
   if(want<=0){
    if(forceNow){
     try{mp.setPlaybackQualityRange('tiny','hd2160');}catch(e){}
     try{mp.setPlaybackQuality('auto');}catch(e){}
    }
    return true;
   }
   var lv=mp.getAvailableQualityLevels()||[];
   var list=[];
   for(var i=0;i<lv.length;i++){var id=lv[i],hh=YQH[id];if(hh)list.push({id:id,h:hh});}
   var chosen=pickTarget(list,want,isBest);
   if(!chosen)return false;
   var curQ='';try{curQ=mp.getPlaybackQuality?String(mp.getPlaybackQuality()||''):'';}catch(e){}
   if(curQ!==chosen.id||forceNow){
    try{if(mp.setPlaybackQualityRange)mp.setPlaybackQualityRange(chosen.id,chosen.id);}catch(e){}
    try{mp.setPlaybackQuality(chosen.id);}catch(e){}
    if(forceNow){
     try{var ct=mp.getCurrentTime?mp.getCurrentTime():-1;if(isFinite(ct)&&ct>0.5&&mp.seekTo)mp.seekTo(ct,true);}catch(e){}
    }
   }
   return curQ===chosen.id;
  }
  var jw=null;try{jw=window.jwplayer&&window.jwplayer();}catch(e){}
  if(jw&&jw.getQualityLevels&&jw.setCurrentQuality){
   var jl=jw.getQualityLevels()||[];
   if(want<=0){
    if(forceNow){for(var j=0;j<jl.length;j++)if(/auto/i.test(String(jl[j]&&jl[j].label||''))){jw.setCurrentQuality(j);break;}}
    return true;
   }
   var jList=[];
   for(var j=0;j<jl.length;j++){
    var lb=String(jl[j]&&jl[j].label||'');
    var hm=lb.match(/(\\d{3,4})p/i);
    var hh=hm?parseInt(hm[1],10):(jl[j]&&jl[j].height?parseInt(jl[j].height,10):0);
    if(hh>=144)jList.push({id:j,h:hh});
   }
   var jc=pickTarget(jList,want,isBest);
   if(jc){try{jw.setCurrentQuality(jc.id);}catch(e){}return true;}
  }
 }catch(e){}
 return false;
}
applyOnce(RST);
if(!window.__axAutoQTimer&&(window.__axPrefQ|0)>0){
 window.__axAutoQTimer=setInterval(function(){
  try{
   if(document.hidden)return;
   if((window.__axPrefQ|0)<=0||(window.__axAutoQTries|0)>=14){
    clearInterval(window.__axAutoQTimer);window.__axAutoQTimer=0;return;
   }
   window.__axAutoQTries=(window.__axAutoQTries|0)+1;
   if(applyOnce(false)||(window.__axAutoQTries|0)>=14){
    window.__axAutoQTries=14;clearInterval(window.__axAutoQTimer);window.__axAutoQTimer=0;
   }
  }catch(e){}
 },900);
}
}catch(e){}})();''';
  }
}

/// Pure-Dart state manager for Kotlin `MediaVisibility.kt` ("Show downloads in Gallery").
class MediaVisibilityPrefs {
  static const String _prefKey = 'media_show_in_gallery';
  static bool _enabled = true;
  static bool _loaded = false;

  static bool get enabled => _enabled;

  static Future<bool> load([SharedPreferences? sp]) async {
    if (_loaded) return _enabled;
    _loaded = true;
    final prefs = sp ?? await AurexPrefs.get();
    _enabled = prefs.getBool(_prefKey) ?? true;
    return _enabled;
  }

  static Future<void> setEnabled(bool on) async {
    _enabled = on;
    final prefs = await AurexPrefs.get();
    await prefs.setBool(_prefKey, on);
  }
}
