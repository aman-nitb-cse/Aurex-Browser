import 'dart:convert';
import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../aurex_blob_store.dart';
import '../aurex_prefs.dart';
import '../rust_core_ffi.dart';
import 'ad_blocker_engine.dart' show BlockCategory;

class SitePerm {
  static const int ask = 0;
  static const int allow = 1;
  static const int block = 2;

  static String label(int v) {
    if (v == allow) return 'Allow';
    if (v == block) return 'Block';
    return 'Ask';
  }
}

enum PermKind {
  camera('Camera'),
  microphone('Microphone'),
  location('Location'),
  notifications('Notifications');

  final String label;
  const PermKind(this.label);

  static PermKind? fromKey(String key) {
    switch (key.toLowerCase()) {
      case 'camera':
        return PermKind.camera;
      case 'microphone':
      case 'mic':
        return PermKind.microphone;
      case 'location':
      case 'geo':
        return PermKind.location;
      case 'notifications':
      case 'notif':
        return PermKind.notifications;
      default:
        return null;
    }
  }
}

enum WarningKind { httpsOnly, sslError, safeBrowsing, badware }

class SitePrivacyRule {
  final String host;
  final bool adblockOff;
  final bool fingerprintOff;
  final int camera;
  final int mic;
  final int location;
  final int notifications;
  final int lastUsedAtMs;

  const SitePrivacyRule({
    required this.host,
    this.adblockOff = false,
    this.fingerprintOff = false,
    this.camera = SitePerm.ask,
    this.mic = SitePerm.ask,
    this.location = SitePerm.ask,
    this.notifications = SitePerm.ask,
    this.lastUsedAtMs = 0,
  });

  bool get hasExplicitPerm =>
      camera != SitePerm.ask ||
      mic != SitePerm.ask ||
      location != SitePerm.ask ||
      notifications != SitePerm.ask;

  bool get isDefault => !adblockOff && !fingerprintOff && !hasExplicitPerm;

  SitePrivacyRule copyWith({
    bool? adblockOff,
    bool? fingerprintOff,
    int? camera,
    int? mic,
    int? location,
    int? notifications,
    int? lastUsedAtMs,
  }) =>
      SitePrivacyRule(
        host: host,
        adblockOff: adblockOff ?? this.adblockOff,
        fingerprintOff: fingerprintOff ?? this.fingerprintOff,
        camera: camera ?? this.camera,
        mic: mic ?? this.mic,
        location: location ?? this.location,
        notifications: notifications ?? this.notifications,
        lastUsedAtMs: lastUsedAtMs ?? this.lastUsedAtMs,
      );

  Map<String, dynamic> toJson() => {
        'h': host,
        'abOff': adblockOff,
        'fpOff': fingerprintOff,
        'cam': camera,
        'mic': mic,
        'loc': location,
        'not': notifications,
        'at': lastUsedAtMs,
      };

  static SitePrivacyRule fromJson(Map<String, dynamic> o) => SitePrivacyRule(
        host: (o['h'] as String?) ?? '',
        adblockOff: (o['abOff'] as bool?) ?? false,
        fingerprintOff: (o['fpOff'] as bool?) ?? false,
        camera: ((o['cam'] as num?)?.toInt() ?? 0).clamp(0, 2),
        mic: ((o['mic'] as num?)?.toInt() ?? 0).clamp(0, 2),
        location: ((o['loc'] as num?)?.toInt() ?? 0).clamp(0, 2),
        notifications: ((o['not'] as num?)?.toInt() ?? 0).clamp(0, 2),
        lastUsedAtMs: (o['at'] as num?)?.toInt() ?? 0,
      );
}

/// Pure-Dart per-site permissions & shield store matching Kotlin `SitePrivacyStore`.
class SitePrivacyStore extends ChangeNotifier {
  static const String _prefKey = 'site_privacy_v1';
  final Map<String, SitePrivacyRule> _map = <String, SitePrivacyRule>{};
  int version = 0;

  static String norm(String host) {
    var h = host.trim().toLowerCase();
    if (h.startsWith('www.')) h = h.substring(4);
    while (h.endsWith('.')) {
      h = h.substring(0, h.length - 1);
    }
    return h;
  }

  Future<void> load([SharedPreferences? sp]) async {
    final prefs = sp ?? await AurexPrefs.get();
    _map.clear();
    final raw = await AurexBlobStore.readString(_prefKey, legacyPrefs: prefs);
    if (raw != null && raw.isNotEmpty) {
      try {
        final list = jsonDecode(raw) as List;
        for (final item in list.whereType<Map>()) {
          final r = SitePrivacyRule.fromJson(Map<String, dynamic>.from(item));
          final h = norm(r.host);
          if (h.isNotEmpty && !r.isDefault) {
            _map[h] = SitePrivacyRule(
              host: h,
              adblockOff: r.adblockOff,
              fingerprintOff: r.fingerprintOff,
              camera: r.camera,
              mic: r.mic,
              location: r.location,
              notifications: r.notifications,
              lastUsedAtMs: r.lastUsedAtMs,
            );
          }
        }
      } catch (_) {}
    }
    version++;
    notifyListeners();
  }

  SitePrivacyRule get(String host) {
    final h = norm(host);
    if (h.isEmpty) return const SitePrivacyRule(host: '');
    return _map[h] ?? SitePrivacyRule(host: h);
  }

  List<SitePrivacyRule> allRules() {
    final list = _map.values.toList();
    list.sort((a, b) => b.lastUsedAtMs.compareTo(a.lastUsedAtMs));
    return list;
  }

  int permissionOf(String host, PermKind kind) {
    final r = get(host);
    switch (kind) {
      case PermKind.camera:
        return r.camera;
      case PermKind.microphone:
        return r.mic;
      case PermKind.location:
        return r.location;
      case PermKind.notifications:
        return r.notifications;
    }
  }

  Future<void> setPermission(String host, PermKind kind, int value) async {
    final h = norm(host);
    if (h.isEmpty) return;
    final cur = _map[h] ?? SitePrivacyRule(host: h);
    final now = DateTime.now().millisecondsSinceEpoch;
    final v = value.clamp(0, 2);
    final next = switch (kind) {
      PermKind.camera => cur.copyWith(camera: v, lastUsedAtMs: now),
      PermKind.microphone => cur.copyWith(mic: v, lastUsedAtMs: now),
      PermKind.location => cur.copyWith(location: v, lastUsedAtMs: now),
      PermKind.notifications => cur.copyWith(notifications: v, lastUsedAtMs: now),
    };
    await _put(h, next);
  }

  Future<void> setAdblockOff(String host, bool off) async {
    final h = norm(host);
    if (h.isEmpty) return;
    final cur = _map[h] ?? SitePrivacyRule(host: h);
    await _put(h, cur.copyWith(adblockOff: off, lastUsedAtMs: DateTime.now().millisecondsSinceEpoch));
  }

  Future<void> setFingerprintOff(String host, bool off) async {
    final h = norm(host);
    if (h.isEmpty) return;
    final cur = _map[h] ?? SitePrivacyRule(host: h);
    await _put(h, cur.copyWith(fingerprintOff: off, lastUsedAtMs: DateTime.now().millisecondsSinceEpoch));
  }

  Future<void> touchSite(String host) async {
    final h = norm(host);
    final cur = _map[h];
    if (cur == null) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (now - cur.lastUsedAtMs > 3600000) {
      _map[h] = cur.copyWith(lastUsedAtMs: now);
      await _save();
    }
  }

  Future<void> resetSitePermissions(String host) async {
    final h = norm(host);
    final cur = _map[h];
    if (cur == null) return;
    await _put(
      h,
      cur.copyWith(
        camera: SitePerm.ask,
        mic: SitePerm.ask,
        location: SitePerm.ask,
        notifications: SitePerm.ask,
      ),
    );
  }

  Future<void> clearAllPermissions() async {
    var changed = false;
    for (final h in _map.keys.toList()) {
      final cur = _map[h];
      if (cur == null || !cur.hasExplicitPerm) continue;
      final next = cur.copyWith(
        camera: SitePerm.ask,
        mic: SitePerm.ask,
        location: SitePerm.ask,
        notifications: SitePerm.ask,
      );
      if (next.isDefault) {
        _map.remove(h);
      } else {
        _map[h] = next;
      }
      changed = true;
    }
    if (changed) {
      version++;
      await _save();
      notifyListeners();
    }
  }

  Future<int> pruneUnusedPermissions(int days) async {
    if (days <= 0) return 0;
    final cutoff = DateTime.now().millisecondsSinceEpoch - days * 86400000;
    var count = 0;
    for (final h in _map.keys.toList()) {
      final cur = _map[h];
      if (cur == null || !cur.hasExplicitPerm) continue;
      if (cur.lastUsedAtMs > 0 && cur.lastUsedAtMs < cutoff) {
        final next = cur.copyWith(
          camera: SitePerm.ask,
          mic: SitePerm.ask,
          location: SitePerm.ask,
          notifications: SitePerm.ask,
        );
        if (next.isDefault) {
          _map.remove(h);
        } else {
          _map[h] = next;
        }
        count++;
      }
    }
    if (count > 0) {
      version++;
      await _save();
      notifyListeners();
    }
    return count;
  }

  Future<void> _put(String h, SitePrivacyRule rule) async {
    if (rule.isDefault) {
      _map.remove(h);
    } else {
      _map[h] = rule;
    }
    version++;
    await _save();
    notifyListeners();
  }

  Future<void> _save() async {
    await AurexBlobStore.writeString(_prefKey, jsonEncode(_map.values.map((r) => r.toJson()).toList()));
  }
}

class BlockedEvent {
  final String host;
  final String pageHost;
  final BlockCategory category;
  final int timeMs;

  const BlockedEvent({
    required this.host,
    required this.pageHost,
    required this.category,
    required this.timeMs,
  });

  Map<String, dynamic> toJson() => {
        'h': host,
        'p': pageHost,
        'c': category.name,
        't': timeMs,
      };

  static BlockedEvent? fromJson(Map<String, dynamic> o) {
    final host = (o['h'] as String?) ?? '';
    final pageHost = (o['p'] as String?) ?? '';
    if (host.isEmpty && pageHost.isEmpty) return null;
    final catName = (o['c'] as String?) ?? 'ad';
    final cat = switch (catName) {
      'tracker' => BlockCategory.tracker,
      'badware' => BlockCategory.badware,
      'popup' => BlockCategory.popup,
      _ => BlockCategory.ad,
    };
    return BlockedEvent(
      host: host.isNotEmpty ? host : pageHost,
      pageHost: pageHost,
      category: cat,
      timeMs: (o['t'] as num?)?.toInt() ?? 0,
    );
  }
}

/// Pure-Dart local Privacy Telemetry store matching Kotlin `PrivacyStats`.
class PrivacyStats extends ChangeNotifier {
  static const String _blobKey = 'privacy_stats_v1';
  static const int _maxDomains = 160;
  static const int _maxRecent = 80;

  int adsBlocked = 0;
  int trackersBlocked = 0;
  int badwareBlocked = 0;
  int popupsBlocked = 0;
  int _lastSavedAtMs = 0;

  final Map<String, int> _domainCounts = <String, int>{};
  final List<BlockedEvent> recent = <BlockedEvent>[];

  Map<String, int> get domainCounts => Map.unmodifiable(_domainCounts);

  Future<void> load([SharedPreferences? sp]) async {
    final prefs = sp ?? await AurexPrefs.get();
    adsBlocked = prefs.getInt('ps_ads') ?? 0;
    trackersBlocked = prefs.getInt('ps_trackers') ?? 0;
    badwareBlocked = prefs.getInt('ps_badware') ?? 0;
    popupsBlocked = prefs.getInt('ps_popups') ?? 0;
    final raw = await AurexBlobStore.readString(_blobKey, legacyPrefs: prefs);
    if (raw != null && raw.isNotEmpty) {
      try {
        final decoded = jsonDecode(raw);
        if (decoded is Map) {
          final dMap = decoded['d'];
          if (dMap is Map) {
            dMap.forEach((k, v) {
              if (k is String && v is num) {
                final clean = SitePrivacyStore.norm(k);
                final count = v.toInt();
                if (clean.isNotEmpty && count > 0) {
                  _domainCounts[clean] = (_domainCounts[clean] ?? 0) + count;
                }
              }
            });
          }
          final rList = decoded['r'];
          if (rList is List && recent.isEmpty) {
            for (final item in rList.whereType<Map>()) {
              final ev = BlockedEvent.fromJson(Map<String, dynamic>.from(item));
              if (ev != null) recent.add(ev);
              if (recent.length >= _maxRecent) break;
            }
          }
        }
      } catch (_) {}
    }
    notifyListeners();
  }

  void record(String host, String pageHost, BlockCategory cat, {int count = 1, bool notify = true}) {
    final n = count < 1 ? 1 : count;
    switch (cat) {
      case BlockCategory.ad:
        adsBlocked += n;
        break;
      case BlockCategory.tracker:
        trackersBlocked += n;
        break;
      case BlockCategory.badware:
        badwareBlocked += n;
        break;
      case BlockCategory.popup:
        popupsBlocked += n;
        break;
    }
    final cleanPage = SitePrivacyStore.norm(pageHost);
    final cleanHost = SitePrivacyStore.norm(host);
    final effectiveHost = cleanHost.isNotEmpty ? cleanHost : cleanPage;
    if (effectiveHost.isNotEmpty) {
      final prev = _domainCounts[effectiveHost] ?? 0;
      if (_domainCounts.length < _maxDomains || prev > 0) {
        _domainCounts[effectiveHost] = prev + n;
      }
      recent.insert(
        0,
        BlockedEvent(
          host: effectiveHost,
          pageHost: cleanPage,
          category: cat,
          timeMs: DateTime.now().millisecondsSinceEpoch,
        ),
      );
      while (recent.length > _maxRecent) {
        recent.removeLast();
      }
    }
    final now = DateTime.now().millisecondsSinceEpoch;
    if (now - _lastSavedAtMs > 4000) {
      _lastSavedAtMs = now;
      persist();
    }
    if (notify) notifyListeners();
  }

  void notifyBatchComplete() => notifyListeners();

  List<MapEntry<String, int>> topBlockedDomains({int limit = 10}) {
    final list = _domainCounts.entries.toList()..sort((a, b) => b.value.compareTo(a.value));
    return list.take(limit).toList(growable: false);
  }

  Future<void> persist() async {
    final sp = await AurexPrefs.get();
    await sp.setInt('ps_ads', adsBlocked);
    await sp.setInt('ps_trackers', trackersBlocked);
    await sp.setInt('ps_badware', badwareBlocked);
    await sp.setInt('ps_popups', popupsBlocked);
    final top = topBlockedDomains(limit: _maxDomains);
    final payload = jsonEncode({
      'd': {for (final e in top) e.key: e.value},
      'r': recent.take(_maxRecent).map((e) => e.toJson()).toList(growable: false),
    });
    await AurexBlobStore.writeString(_blobKey, payload);
  }

  Future<void> reset() async {
    adsBlocked = 0;
    trackersBlocked = 0;
    badwareBlocked = 0;
    popupsBlocked = 0;
    _domainCounts.clear();
    recent.clear();
    await persist();
    notifyListeners();
  }
}

class PrivacyScripts {
  static const String gpcJs = r'''(function(){
try{
 if(window.__aurexGpc)return;window.__aurexGpc=1;
 if(typeof Navigator!=='undefined'&&Navigator.prototype){
  Object.defineProperty(Navigator.prototype,'globalPrivacyControl',{get:function(){return true;},configurable:true});
 }
}catch(e){}
})();''';

  static const String webrtcShieldJs = r'''(function(){
try{
 if(window.__aurexWebRtc)return;window.__aurexWebRtc=1;
 var RTCPC=window.RTCPeerConnection||window.webkitRTCPeerConnection;
 if(!RTCPC||!RTCPC.prototype)return;
 var origSet=RTCPC.prototype.addIceCandidate;
 var stripHost=function(cand){
  if(!cand||typeof cand!=='string')return false;
  return /\btyp\s+host\b/i.test(cand)||/\b(?:10|127|192\.168|172\.(?:1[6-9]|2\d|3[01]))\.\d+\.\d+\b/.test(cand);
 };
 var origDesc=Object.getOwnPropertyDescriptor(RTCPC.prototype,'onicecandidate');
 if(origDesc&&origDesc.set){
  Object.defineProperty(RTCPC.prototype,'onicecandidate',{
   configurable:true,
   get:origDesc.get,
   set:function(fn){
    if(typeof fn!=='function'){return origDesc.set.call(this,fn);}
    return origDesc.set.call(this,function(ev){
     if(ev&&ev.candidate&&stripHost(ev.candidate.candidate))return;
     return fn.call(this,ev);
    });
   }
  });
 }
 var origAEL=RTCPC.prototype.addEventListener;
 if(origAEL){
  RTCPC.prototype.addEventListener=function(type,listener,opts){
   if(type==='icecandidate'&&typeof listener==='function'){
    var wrapped=function(ev){
     if(ev&&ev.candidate&&stripHost(ev.candidate.candidate))return;
     return listener.call(this,ev);
    };
    return origAEL.call(this,type,wrapped,opts);
   }
   return origAEL.call(this,type,listener,opts);
  };
 }
 if(origSet){
  RTCPC.prototype.addIceCandidate=function(c){
   if(c&&c.candidate&&stripHost(c.candidate))return Promise.resolve();
   return origSet.apply(this,arguments);
  };
 }
 var ldDesc=Object.getOwnPropertyDescriptor(RTCPC.prototype,'localDescription');
 if(ldDesc&&ldDesc.get){
  Object.defineProperty(RTCPC.prototype,'localDescription',{
   configurable:true,
   get:function(){
    var d=ldDesc.get.call(this);
    if(!d||typeof d.sdp!=='string')return d;
    var clean=d.sdp.split('\r\n').filter(function(l){return !(l.indexOf('a=candidate:')===0&&stripHost(l));}).join('\r\n');
    return {type:d.type,sdp:clean};
   }
  });
 }
}catch(e){}
})();''';

  static const String fingerprintShieldJs = r'''(function(){
try{
 if(window.__aurexFp)return;window.__aurexFp=1;
 var hostStr=location.hostname||'';
 if(/(^|\.)(google\.com|google\.co\.in|youtube\.com|github\.com|gitlab\.com|chatgpt\.com|openai\.com|claude\.ai|amazon\.(in|com)|flipkart\.com|wikipedia\.org|reddit\.com|x\.com|twitter\.com|netflix\.com|spotify\.com|hotstar\.com|jiocinema\.com|imdb\.com|microsoft\.com|apple\.com)$/i.test(hostStr))return;
 var B=window.AurexAdGuard;
 if(B&&typeof B.fpExempt==='function'&&B.fpExempt()===true)return;
 hostStr=hostStr||'a';
 var hSeed=0x5A;
 for(var hi=0;hi<hostStr.length;hi++){hSeed=((hSeed*31)+hostStr.charCodeAt(hi))&255;}
 var seed=(hSeed^0x3D)||37;
 /* 1. Hardware, memory, battery & Client Hints normalization */
 try{
  if(typeof Navigator!=='undefined'&&Navigator.prototype){
   Object.defineProperty(Navigator.prototype,'hardwareConcurrency',{get:function(){return 4;},configurable:true});
   Object.defineProperty(Navigator.prototype,'deviceMemory',{get:function(){return 4;},configurable:true});
   if(typeof Navigator.prototype.getBattery==='function'){
    Navigator.prototype.getBattery=function(){
     return Promise.resolve({charging:true,chargingTime:0,dischargingTime:Infinity,level:1,addEventListener:function(){},removeEventListener:function(){}});
    };
   }
  }
 }catch(e){}
 /* 2. Canvas 2D subtle 1-LSB perturbation on readback only */
 try{
  if(typeof CanvasRenderingContext2D!=='undefined'){
   var origGID=CanvasRenderingContext2D.prototype.getImageData;
   CanvasRenderingContext2D.prototype.getImageData=function(x,y,w,h){
    var img=origGID.apply(this,arguments);
    try{
     var d=img&&img.data;
     if(d&&d.length>=16&&w<=512&&h<=512){
      var step=Math.max(4,Math.floor(d.length/64)*4);
      for(var i=0;i<d.length;i+=step){d[i]=(d[i]^(seed&1))&255;}
     }
    }catch(e){}
    return img;
   };
  }
  if(typeof HTMLCanvasElement!=='undefined'){
   var origToUrl=HTMLCanvasElement.prototype.toDataURL;
   HTMLCanvasElement.prototype.toDataURL=function(){
    try{
     if(this.width>0&&this.height>0&&this.width<=400&&this.height<=200){
      var ctx=this.getContext&&this.getContext('2d');
      if(ctx){
       ctx.fillStyle='rgba(0,0,0,0.004)';
       ctx.fillRect(seed%Math.max(1,this.width),seed%Math.max(1,this.height),1,1);
      }
     }
    }catch(e){}
    return origToUrl.apply(this,arguments);
   };
  }
 }catch(e){}
 /* 3. WebGL readPixels subtle 1-LSB perturbation (preserves GPU vendor/renderer so media & anti-bot never break) */
 try{
  var patchGl=function(proto){
   if(!proto||!proto.readPixels)return;
   var origRP=proto.readPixels;
   proto.readPixels=function(x,y,w,h,fmt,type,pixels){
    origRP.apply(this,arguments);
    try{
     if(pixels&&pixels.length>=16&&w<=512&&h<=512){
      var step=Math.max(4,Math.floor(pixels.length/64)*4);
      for(var i=0;i<pixels.length;i+=step){pixels[i]=(pixels[i]^(seed&1))&255;}
     }
    }catch(e){}
   };
  };
  if(typeof WebGLRenderingContext!=='undefined')patchGl(WebGLRenderingContext.prototype);
  if(typeof WebGL2RenderingContext!=='undefined')patchGl(WebGL2RenderingContext.prototype);
 }catch(e){}
 /* 4. AudioContext readback micro-noise */
 try{
  if(typeof AudioBuffer!=='undefined'&&AudioBuffer.prototype.getChannelData){
   var origCD=AudioBuffer.prototype.getChannelData;
   AudioBuffer.prototype.getChannelData=function(){
    var arr=origCD.apply(this,arguments);
    try{
     if(arr&&arr.length>0&&!arr.__aurexNoised){
      arr.__aurexNoised=true;
      var n=Math.min(arr.length,128);
      for(var i=0;i<n;i+=16){arr[i]+=((seed&7)-3)*1e-7;}
     }
    }catch(e){}
    return arr;
   };
  }
 }catch(e){}
}catch(e){}
})();''';

  /// Auto-rejects cookie consent banners (OneTrust, Cookiebot, Quantcast, Didomi, Sourcepoint, TrustArc)
  /// without breaking page scrolling or interactive modals.
  static const String cookieBannerAutoDismissJs = r'''(function(){
try{
 if(window.__aurexCookieDismiss)return;window.__aurexCookieDismiss=1;
 var SELS=[
  '#onetrust-reject-all-handler',
  '#CybotCookiebotDialogBodyButtonDecline',
  '#didomi-notice-disagree-button',
  'button[data-testid="reject-all"]',
  'button[aria-label*="Reject all" i]',
  'button[aria-label*="Decline all" i]',
  '.qc-cmp2-summary-buttons button[mode="secondary"]',
  '.fc-cta-do-not-consent',
  '.cmp-reject-all',
  'button.sp_choice_type_13',
  '#truste-consent-required'
 ];
 var clicked=false;
 function sweep(){
  if(clicked)return;
  for(var i=0;i<SELS.length;i++){
   var el=document.querySelector(SELS[i]);
   if(el&&el.offsetParent!==null){
    try{el.click();clicked=true;return;}catch(e){}
   }
  }
 }
 sweep();
 setTimeout(sweep,750);
 setTimeout(sweep,2000);
}catch(e){}
})();''';
}

/// Fast, zero-regex URL tracking parameter & bounce-redirect sanitizer.
class PrivacyUrlSanitizer {
  static const Set<String> _exactTrackingParams = <String>{
    'fbclid', 'gclid', 'gbraid', 'wbraid', 'dclid', 'msclkid', 'ttclid', 'twclid',
    'yclid', 'mc_cid', 'mc_eid', 'igshid', 'igsh', 'si', 'ref_src', 'ref_url',
    'spm', '_hsenc', '_hsmi', 'vero_id', 'mkt_tok', 'oly_anon_id', 'oly_enc_id',
    'rb_clickid', 's_cid', 'wickedid', 'scid', 'zanpid', 'icid', 'ncid', 'sr_share',
    'share_id', '__tn__', 'mibextid', 'epik', 'pp', 'feature',
  };

  static const List<String> _trackingPrefixes = <String>[
    'utm_', 'hsa_', 'ga_', 'pk_', 'mtm_', 'matomo_', 'pf_rd_', 'pd_rd_',
  ];

  static const Map<String, List<String>> _bounceHosts = <String, List<String>>{
    'l.facebook.com': ['u'],
    'lm.facebook.com': ['u'],
    'l.instagram.com': ['u'],
    'out.reddit.com': ['url'],
    'www.google.com': ['url', 'q'],
    'google.com': ['url', 'q'],
    'www.youtube.com': ['q'],
    'youtube.com': ['q'],
    't.umblr.com': ['z'],
    'l.messenger.com': ['u'],
    'vk.com': ['to'],
  };

  /// Unwraps known bounce-tracking redirectors (l.facebook.com, out.reddit.com, youtube/redirect, google/url)
  /// to their direct destination URL, then strips tracking parameters.
  static String unwrapBounceRedirect(String rawUrl) {
    final trimmed = rawUrl.trim();
    if (trimmed.isEmpty) return rawUrl;
    final ffi = AurexRustCoreFfi.instance;
    if (ffi.isAvailable) {
      return ffi.sanitizeUrl(trimmed);
    }
    final uri = Uri.tryParse(trimmed);
    if (uri == null || (uri.scheme != 'http' && uri.scheme != 'https')) return rawUrl;
    final host = uri.host.toLowerCase();
    final path = uri.path.toLowerCase();
    if ((host == 'www.google.com' || host == 'google.com') && path != '/url') {
      return stripTrackingParams(rawUrl);
    }
    if ((host == 'www.youtube.com' || host == 'youtube.com') && path != '/redirect') {
      return stripTrackingParams(rawUrl);
    }
    if (host == 'vk.com' && path != '/away.php') {
      return stripTrackingParams(rawUrl);
    }
    final keys = _bounceHosts[host];
    if (keys != null) {
      for (final k in keys) {
        final target = uri.queryParameters[k]?.trim() ?? '';
        if (target.startsWith('http://') || target.startsWith('https://')) {
          return stripTrackingParams(target);
        }
      }
    }
    return stripTrackingParams(rawUrl);
  }

  static bool isTrackingParam(String key) {
    final k = key.toLowerCase();
    if (_exactTrackingParams.contains(k)) return true;
    for (final p in _trackingPrefixes) {
      if (k.startsWith(p)) return true;
    }
    return false;
  }

  /// Returns a cleaned URL with tracking query parameters removed, or the original URL if unchanged.
  static String stripTrackingParams(String rawUrl) {
    if (rawUrl.isEmpty || !rawUrl.contains('?')) return rawUrl;
    final ffi = AurexRustCoreFfi.instance;
    if (ffi.isAvailable) {
      return ffi.sanitizeUrl(rawUrl);
    }
    final uri = Uri.tryParse(rawUrl);
    if (uri == null || !uri.hasQuery || uri.queryParametersAll.isEmpty) return rawUrl;

    var removed = false;
    final cleanParams = <String, List<String>>{};
    uri.queryParametersAll.forEach((k, values) {
      if (isTrackingParam(k)) {
        removed = true;
      } else {
        cleanParams[k] = values;
      }
    });
    if (!removed) return rawUrl;
    if (cleanParams.isEmpty) {
      return uri.replace(query: '').toString().replaceFirst(RegExp(r'\?(?=#|$)'), '');
    }
    return uri.replace(queryParameters: cleanParams).toString();
  }
}
