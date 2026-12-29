import 'dart:async';
import 'dart:convert';
import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';
import '../aurex_prefs.dart';
import '../native_bridge.dart';

/// One hidden webpage element or popup window saved for a website.
class HiddenItem {
  final String selector;
  final String label;
  final bool isModal;
  final int addedAt;

  const HiddenItem({
    required this.selector,
    required this.label,
    this.isModal = false,
    required this.addedAt,
  });

  Map<String, dynamic> toJson() => {
        's': selector,
        'l': label,
        'm': isModal,
        't': addedAt,
      };

  factory HiddenItem.fromJson(Map<String, dynamic> m) => HiddenItem(
        selector: ((m['s'] as String?) ?? '').trim(),
        label: ((m['l'] as String?) ?? '').trim().isEmpty
            ? 'Hidden item'
            : ((m['l'] as String?) ?? '').trim(),
        isModal: (m['m'] as bool?) ?? false,
        addedAt: (m['t'] as num?)?.toInt() ?? 0,
      );
}

/// Live state for an active Safari-style "Hide Distracting Items" selection session.
class DistractionSession {
  final int tabId;
  final String host;
  final bool incognito;

  bool hasSelection = false;
  bool canExpand = false;
  bool canShrink = false;
  final List<String> undoStack = [];
  bool hudVisible = true;

  DistractionSession({
    required this.tabId,
    required this.host,
    required this.incognito,
  });
}

/// Per-website persistent store for "Hide Distracting Items":
/// - Normal tabs: saved per normalized domain in SharedPreferences (`aurex_distractions_v1`).
/// - Private / Incognito tabs: strictly RAM-only, cleared automatically when Private tabs close.
/// - O(1) cached CSS generation + native Kotlin sync for 0ms flash at document-start.
class DistractionStore extends ChangeNotifier {
  static const String _prefsKey = 'aurex_distractions_v1';

  final Map<String, List<HiddenItem>> _persistentMap = {};
  final Map<String, List<HiddenItem>> _privateMap = {};
  final Map<String, String> _cssCache = {};

  int _version = 0;
  int get version => _version;

  static String hostKey(String? rawHost) {
    final h = (rawHost ?? '').trim().toLowerCase();
    if (h.isEmpty) return '';
    return h.startsWith('www.') ? h.substring(4) : h;
  }

  static bool _isSafeAtomSelector(String part) {
    final s = part.trim().toLowerCase();
    if (s.isEmpty || s.length > 520) return false;
    const blocked = {
      '*', 'html', 'body', 'head', 'main',
      'div', 'section', 'article', 'p', 'a', 'span',
      'ul', 'ol', 'li', 'form', 'table', 'img',
      '#app', '#root', '#__next', '#__nuxt', '#content', '#page', '#page-manager',
      'ytm-app', 'ytd-app', 'ytmusic-app', 'ytmusic-app-layout',
      'ytmusic-browse-response', 'ytd-browse', 'ytm-browse',
      'yt-button-renderer', 'yt-icon-button', 'tp-yt-paper-button',
      'tp-yt-iron-overlay-backdrop',
    };
    return !blocked.contains(s);
  }

  static bool _isSafeSingleSelector(String part) {
    final s = part.trim();
    if (s.isEmpty || s.length > 680) return false;
    if (s.contains('>>>')) {
      final segs = s.split('>>>').map((e) => e.trim()).toList();
      if (segs.length < 2 || segs.length > 4) return false;
      return segs.every(_isSafeAtomSelector);
    }
    return _isSafeAtomSelector(s);
  }

  static bool isSafeSelector(String sel) {
    final s = sel.trim();
    if (s.isEmpty || s.length > 960) return false;
    final lower = s.toLowerCase();
    if (s.contains('{') || s.contains('}') || s.contains('/*') || s.contains('*/') || lower.contains('</style')) {
      return false;
    }
    final parts = s.split(',');
    if (parts.isEmpty || parts.length > 4) return false;
    return parts.every(_isSafeSingleSelector);
  }

  Future<void> load([SharedPreferences? prefs]) async {
    final sp = prefs ?? await AurexPrefs.get();
    final raw = sp.getString(_prefsKey);
    _persistentMap.clear();
    _cssCache.clear();
    if (raw != null && raw.isNotEmpty) {
      try {
        final root = jsonDecode(raw);
        if (root is Map) {
          root.forEach((origKey, val) {
            final host = hostKey(origKey?.toString());
            if (host.isEmpty || val is! List) return;
            final list = _persistentMap.putIfAbsent(host, () => <HiddenItem>[]);
            for (final e in val) {
              if (e is! Map) continue;
              final item = HiddenItem.fromJson(Map<String, dynamic>.from(e));
              if (item.selector.isEmpty || !isSafeSelector(item.selector)) continue;
              if (list.any((x) => x.selector == item.selector)) continue;
              list.add(item);
            }
            if (list.isEmpty) _persistentMap.remove(host);
          });
        }
      } catch (_) {}
    }
    _version++;
    _syncAllNormalToNative();
    notifyListeners();
  }

  Future<void> _saveToPrefs() async {
    try {
      final sp = await AurexPrefs.get();
      if (_persistentMap.isEmpty) {
        await sp.remove(_prefsKey);
        return;
      }
      final root = <String, dynamic>{};
      _persistentMap.forEach((host, list) {
        if (list.isNotEmpty) {
          root[host] = list.map((e) => e.toJson()).toList();
        }
      });
      await sp.setString(_prefsKey, jsonEncode(root));
    } catch (_) {}
  }

  void _invalidateCache(String key, bool incognito) {
    _cssCache.remove('${incognito ? "p" : "n"}|$key');
  }

  void _syncHostToNative(String key, bool incognito) {
    unawaited(NativeBridge.syncDistractionCss(
      key,
      incognito,
      cssFor(key, incognito),
    ));
  }

  void _syncAllNormalToNative() {
    final map = <String, String>{};
    for (final host in _persistentMap.keys) {
      final css = cssFor(host, false);
      if (css.isNotEmpty) map[host] = css;
    }
    unawaited(NativeBridge.syncAllDistractionCss(map));
  }

  List<HiddenItem> itemsFor(String? host, bool incognito) {
    final key = hostKey(host);
    if (key.isEmpty) return const [];
    final map = incognito ? _privateMap : _persistentMap;
    return List<HiddenItem>.unmodifiable(map[key] ?? const []);
  }

  int countFor(String? host, bool incognito) {
    final key = hostKey(host);
    if (key.isEmpty) return 0;
    final map = incognito ? _privateMap : _persistentMap;
    return map[key]?.length ?? 0;
  }

  String cssFor(String? host, bool incognito) {
    final key = hostKey(host);
    if (key.isEmpty) return '';
    final cacheKey = '${incognito ? "p" : "n"}|$key';
    final cached = _cssCache[cacheKey];
    if (cached != null) return cached;
    final items = itemsFor(key, incognito);
    if (items.isEmpty) {
      _cssCache[cacheKey] = '';
      return '';
    }
    final sb = StringBuffer();
    var hasModal = false;
    for (final item in items) {
      final rawParts = item.selector.split(',').map((e) => e.trim()).where((e) => e.isNotEmpty);
      final lightParts = <String>[];
      for (final p in rawParts) {
        if (p.contains('>>>')) {
          sb.write('/*AX_SHADOW:');
          sb.write(p);
          sb.write('*/\n');
        } else {
          lightParts.add(p);
        }
      }
      if (lightParts.isNotEmpty) {
        final joined = lightParts.join(', ');
        sb.write(joined);
        sb.write('{display:none!important;visibility:hidden!important;opacity:0!important;pointer-events:none!important;}\n');
        if (item.isModal) {
          for (final lp in lightParts) {
            if (lp.toLowerCase().contains('dialog') || lp.toLowerCase().contains('popover')) {
              sb.write('$lp::backdrop{display:none!important;opacity:0!important;pointer-events:none!important;}\n');
            }
          }
        }
      }
      if (item.isModal) hasModal = true;
    }
    if (hasModal) {
      sb.write('/*AX_MODAL*/\n');
      sb.write('html,body{overflow-y:auto!important;touch-action:auto!important;}\n');
      sb.write('html.no-scroll,html.noscroll,html.overflow-hidden,html.scroll-lock,html.lock-scroll,body.modal-open,body.no-scroll,body.noscroll,body.scroll-lock,body.lock-scroll,body.stop-scrolling,body.overflow-hidden,html[style*="overflow: hidden"],html[style*="overflow:hidden"],body[style*="position: fixed"],body[style*="position:fixed"]{position:static!important;overflow-y:auto!important;touch-action:auto!important;}\n');
    }
    final built = sb.toString();
    _cssCache[cacheKey] = built;
    return built;
  }

  bool add(String? host, HiddenItem item, bool incognito) {
    final key = hostKey(host);
    if (key.isEmpty || !isSafeSelector(item.selector)) return false;
    final map = incognito ? _privateMap : _persistentMap;
    final list = map.putIfAbsent(key, () => <HiddenItem>[]);
    if (list.any((e) => e.selector == item.selector)) return false;
    if (list.length >= 80) list.removeAt(0);
    list.add(item);
    _invalidateCache(key, incognito);
    _version++;
    if (!incognito) unawaited(_saveToPrefs());
    _syncHostToNative(key, incognito);
    notifyListeners();
    return true;
  }

  bool remove(String? host, String selector, bool incognito) {
    final key = hostKey(host);
    if (key.isEmpty) return false;
    final map = incognito ? _privateMap : _persistentMap;
    final list = map[key];
    if (list == null) return false;
    final before = list.length;
    list.removeWhere((e) => e.selector == selector);
    if (list.length == before) return false;
    if (list.isEmpty) map.remove(key);
    _invalidateCache(key, incognito);
    _version++;
    if (!incognito) unawaited(_saveToPrefs());
    _syncHostToNative(key, incognito);
    notifyListeners();
    return true;
  }

  int clearHost(String? host, bool incognito) {
    final key = hostKey(host);
    if (key.isEmpty) return 0;
    final map = incognito ? _privateMap : _persistentMap;
    final removed = map.remove(key)?.length ?? 0;
    if (removed == 0) return 0;
    _invalidateCache(key, incognito);
    _version++;
    if (!incognito) unawaited(_saveToPrefs());
    _syncHostToNative(key, incognito);
    notifyListeners();
    return removed;
  }

  void clearPrivate() {
    if (_privateMap.isEmpty) return;
    for (final k in _privateMap.keys) {
      _invalidateCache(k, true);
    }
    _privateMap.clear();
    _version++;
    unawaited(NativeBridge.clearDistractionCss(incognitoOnly: true));
    notifyListeners();
  }

  void clearAll() {
    _persistentMap.clear();
    _privateMap.clear();
    _cssCache.clear();
    _version++;
    unawaited(_saveToPrefs());
    unawaited(NativeBridge.clearDistractionCss(incognitoOnly: false));
    notifyListeners();
  }

  List<MapEntry<String, List<HiddenItem>>> allPersistentEntries() {
    final out = _persistentMap.entries
        .map((e) => MapEntry(e.key, List<HiddenItem>.unmodifiable(e.value)))
        .toList();
    out.sort((a, b) {
      final at = a.value.fold<int>(0, (m, e) => e.addedAt > m ? e.addedAt : m);
      final bt = b.value.fold<int>(0, (m, e) => e.addedAt > m ? e.addedAt : m);
      return bt.compareTo(at);
    });
    return out;
  }

  int get totalPersistentCount =>
      _persistentMap.values.fold<int>(0, (sum, list) => sum + list.length);

  int get totalPersistentSites => _persistentMap.length;

  /// Serializes persistent hidden items in the same JSON schema used by
  /// Aurex-browser-old (`{"host":[{"s":...,"l":...,"m":...,"t":...}]}`).
  String exportBackupJson() {
    if (_persistentMap.isEmpty) return '';
    final root = <String, dynamic>{};
    _persistentMap.forEach((host, items) {
      if (items.isNotEmpty) {
        root[host] = items.map((e) => e.toJson()).toList();
      }
    });
    return root.isEmpty ? '' : jsonEncode(root);
  }

  /// Merges hidden items from either a JSON string or decoded Map (compatible
  /// with both Aurex-Browser and Aurex-browser-old backups).
  Future<int> importBackupJson(Object? raw) async {
    if (raw == null) return 0;
    Map<String, dynamic>? decoded;
    try {
      if (raw is String) {
        final t = raw.trim();
        if (t.isEmpty) return 0;
        final obj = jsonDecode(t);
        if (obj is Map) decoded = Map<String, dynamic>.from(obj);
      } else if (raw is Map) {
        decoded = Map<String, dynamic>.from(raw);
      }
    } catch (_) {
      return 0;
    }
    if (decoded == null || decoded.isEmpty) return 0;
    var imported = 0;
    decoded.forEach((rawHost, rawList) {
      final key = hostKey(rawHost);
      if (key.isEmpty || rawList is! List) return;
      final list = _persistentMap.putIfAbsent(key, () => <HiddenItem>[]);
      final existing = list.map((e) => e.selector).toSet();
      for (final entry in rawList) {
        if (entry is! Map) continue;
        final item = HiddenItem.fromJson(Map<String, dynamic>.from(entry));
        if (!isSafeSelector(item.selector)) continue;
        if (list.length >= 60) break;
        if (existing.add(item.selector)) {
          list.add(item);
          imported++;
        }
      }
      if (list.isEmpty) {
        _persistentMap.remove(key);
      } else {
        _invalidateCache(key, false);
      }
    });
    if (imported > 0) {
      _version++;
      await _saveToPrefs();
      _syncAllNormalToNative();
      notifyListeners();
    }
    return imported;
  }
}

/// Universal 120 FPS Safari-Grade Distraction Control JS Engine:
/// - 100% Trusted Types CSP compliant (ZERO innerHTML -> works on YouTube, Google, Gmail, ChatGPT, GitHub).
/// - CSSStyleSheet / adoptedStyleSheets fallback for strict style-src CSP sites.
/// - Dual-layer GPU translate3d lockstep tracking + ResizeObserver + visualViewport sync.
/// - Zero-GC 120 FPS Thanos-snap particle dissolve.
class DistractionJs {
  static String applyCssJs(String css) {
    final q = jsonEncode(css);
    return "(function(){try{if(window.__axHideApply){window.__axHideApply($q);return;}"
        "var id='aurex-hide-css',st=document.getElementById(id),c=$q;"
        "if(!c){if(st)st.remove();return;}"
        "if(!st){st=document.createElement('style');st.id=id;(document.head||document.documentElement).appendChild(st);}"
        "st.textContent=c;}catch(e){}})();";
  }

  static String revealSelectorJs(String selector) {
    final q = jsonEncode(selector);
    return "(function(){try{if(window.__axHideReveal)window.__axHideReveal($q);}catch(e){}})();";
  }

  static String enterPickerJs(String initialCss, {int bottomSafePx = 166}) =>
      'window.__axDcBottomSafe=$bottomSafePx;\n$bootJs\n;${applyCssJs(initialCss)}\n;$pickerJs';

  static const String exitPickerJs =
      'try{if(window.__axDc&&window.__axDc.stop)window.__axDc.stop();}catch(e){}';

  static const String expandJs =
      'try{if(window.__axDc&&window.__axDc.expand)window.__axDc.expand();}catch(e){}';

  static const String shrinkJs =
      'try{if(window.__axDc&&window.__axDc.shrink)window.__axDc.shrink();}catch(e){}';

  static const String hideNowJs =
      'try{if(window.__axDc&&window.__axDc.hideNow)window.__axDc.hideNow();}catch(e){}';

  static const String bootJs = r"""(function(){try{
if(window!==window.top)return;
if(window.__axHideBoot)return;
window.__axHideBoot=1;
var SID='aurex-hide-css',RSID='aurex-hide-rev',curCss='',adoptedSheet=null;
var shadowRules=[],shadowSheets=new Map(),guardMo=null,guardRaf=0,guardTimer=0,spaHooked=0;
function syncAdopted(css){
 try{
  if(typeof CSSStyleSheet!=='function'||!('adoptedStyleSheets' in document))return;
  if(!css){
   if(adoptedSheet){
    document.adoptedStyleSheets=Array.prototype.filter.call(document.adoptedStyleSheets,function(x){return x!==adoptedSheet;});
    adoptedSheet=null;
   }
   return;
  }
  if(!adoptedSheet){
   adoptedSheet=new CSSStyleSheet();
   document.adoptedStyleSheets=Array.prototype.concat.call([],Array.prototype.slice.call(document.adoptedStyleSheets),[adoptedSheet]);
  }
  adoptedSheet.replaceSync(css);
 }catch(e){}
}
function parseShadowRules(css){
 var out=[];
 if(!css||css.indexOf('/*AX_SHADOW:')<0)return out;
 var re=/\/\*AX_SHADOW:([\s\S]*?)\*\//g,m;
 while((m=re.exec(css))!==null){
  var raw=(m[1]||'').trim();
  if(!raw)continue;
  var parts=raw.split('>>>').map(function(x){return x.trim();}).filter(Boolean);
  if(parts.length>=2&&parts.length<=4)out.push(parts);
 }
 return out;
}
function queryShadowTargets(parts){
 var roots=[document];
 for(var i=0;i<parts.length-1;i++){
  var next=[];
  for(var r=0;r<roots.length;r++){
   try{
    var hosts=roots[r].querySelectorAll(parts[i]);
    for(var h=0;h<hosts.length&&h<40;h++){
     if(hosts[h]&&hosts[h].shadowRoot)next.push(hosts[h].shadowRoot);
    }
   }catch(e){}
  }
  roots=next;
  if(!roots.length)break;
 }
 return roots;
}
function applyShadowRules(){
 try{
  var activeRoots=new Map();
  for(var i=0;i<shadowRules.length;i++){
   var parts=shadowRules[i];
   var innerSel=parts[parts.length-1];
   var roots=queryShadowTargets(parts);
   for(var r=0;r<roots.length;r++){
    var sr=roots[r];
    var prev=activeRoots.get(sr)||'';
    var rule=innerSel+'{display:none!important;visibility:hidden!important;opacity:0!important;pointer-events:none!important;}';
    activeRoots.set(sr,prev?(prev+'\n'+rule):rule);
   }
  }
  shadowSheets.forEach(function(sheet,sr){
   if(!activeRoots.has(sr)){
    try{
     if(sr.adoptedStyleSheets){
      sr.adoptedStyleSheets=Array.prototype.filter.call(sr.adoptedStyleSheets,function(x){return x!==sheet;});
     }
    }catch(e){}
    try{var sEl=sr.getElementById?sr.getElementById(SID):sr.querySelector('#'+SID);if(sEl)sEl.remove();}catch(e){}
    shadowSheets.delete(sr);
   }
  });
  activeRoots.forEach(function(css,sr){
   var ok=false;
   try{
    if(typeof CSSStyleSheet==='function'&&'adoptedStyleSheets' in sr){
     var sh=shadowSheets.get(sr);
     if(!sh){
      sh=new CSSStyleSheet();
      sr.adoptedStyleSheets=Array.prototype.concat.call([],Array.prototype.slice.call(sr.adoptedStyleSheets),[sh]);
      shadowSheets.set(sr,sh);
     }
     sh.replaceSync(css);
     ok=true;
    }
   }catch(e){}
   if(!ok){
    try{
     var sEl=sr.getElementById?sr.getElementById(SID):sr.querySelector('#'+SID);
     if(!sEl){sEl=document.createElement('style');sEl.id=SID;sr.appendChild(sEl);}
     if(sEl.textContent!==css)sEl.textContent=css;
     if(!shadowSheets.has(sr))shadowSheets.set(sr,null);
    }catch(e){}
   }
  });
 }catch(e){}
}
function unlockModalLocks(){
 if(!curCss||curCss.indexOf('/*AX_MODAL*/')<0)return;
 try{
  [document.documentElement,document.body].forEach(function(n){
   if(!n||!n.style)return;
   var cs=getComputedStyle(n);
   if(cs.overflow==='hidden'||cs.overflowY==='hidden'||cs.overflow==='clip'){n.style.setProperty('overflow-y','auto','important');}
   if(cs.position==='fixed'){n.style.setProperty('position','static','important');}
   if(cs.touchAction==='none'){n.style.setProperty('touch-action','auto','important');}
   if(cs.pointerEvents==='none'){n.style.setProperty('pointer-events','auto','important');}
  });
  var kids=document.body?document.body.children:[];
  for(var i=0;i<kids.length&&i<40;i++){
   var k=kids[i];
   if(!k||k.nodeType!==1||k.hasAttribute('data-ax-d'))continue;
   var kcs=getComputedStyle(k);
   if(kcs.display==='none'||kcs.visibility==='hidden')continue;
   if(k.hasAttribute('inert'))k.removeAttribute('inert');
   if(k.getAttribute('aria-hidden')==='true')k.removeAttribute('aria-hidden');
  }
 }catch(e){}
}
function stopGuard(){
 if(guardMo){try{guardMo.disconnect();}catch(e){}guardMo=null;}
 if(guardRaf){cancelAnimationFrame(guardRaf);guardRaf=0;}
 if(guardTimer){clearTimeout(guardTimer);guardTimer=0;}
}
function startGuard(){
 if(!curCss){stopGuard();return;}
 if(!spaHooked){
  spaHooked=1;
  ['DOMContentLoaded','popstate','hashchange','pageshow','yt-navigate-finish','yt-page-data-updated'].forEach(function(ev){
   window.addEventListener(ev,ensureStyle,{passive:true});
  });
  try{
   var oPush=history.pushState,oRep=history.replaceState;
   if(typeof oPush==='function'){
    history.pushState=function(){var r=oPush.apply(this,arguments);setTimeout(ensureStyle,60);return r;};
   }
   if(typeof oRep==='function'){
    history.replaceState=function(){var r=oRep.apply(this,arguments);setTimeout(ensureStyle,60);return r;};
   }
  }catch(e){}
 }
 if(!guardMo&&document.documentElement&&typeof MutationObserver==='function'){
  try{
   guardMo=new MutationObserver(function(){
    if(!curCss){stopGuard();return;}
    if(document.hidden)return;
    var needLight=!document.getElementById(SID);
    var needShadow=shadowRules.length>0;
    var needModal=curCss.indexOf('/*AX_MODAL*/')>=0;
    if(!needLight&&!needShadow&&!needModal)return;
    if(needLight&&!guardRaf){
     guardRaf=requestAnimationFrame(function(){
      guardRaf=0;
      if(!curCss||document.hidden)return;
      if(!document.getElementById(SID))applyCss(curCss);
     });
    }
    if((needShadow||needModal)&&!guardTimer){
     guardTimer=setTimeout(function(){
      guardTimer=0;
      if(!curCss||document.hidden)return;
      if(shadowRules.length)applyShadowRules();
      if(curCss.indexOf('/*AX_MODAL*/')>=0)unlockModalLocks();
     },200);
    }
   });
   guardMo.observe(document.documentElement,{childList:true,subtree:true});
  }catch(e){}
 }
}
function applyCss(css){
 curCss=css||'';
 shadowRules=parseShadowRules(curCss);
 var st=document.getElementById(SID);
 if(!curCss){
  if(st)st.remove();
  syncAdopted('');
  applyShadowRules();
  stopGuard();
  if(window.__axDc&&window.__axDc.resync)window.__axDc.resync();
  return;
 }
 syncAdopted(curCss);
 var h=document.head||document.documentElement;
 if(h){
  if(!st){st=document.createElement('style');st.id=SID;h.appendChild(st);}
  if(st.textContent!==curCss)st.textContent=curCss;
 }
 if(shadowRules.length)applyShadowRules();
 if(curCss.indexOf('/*AX_MODAL*/')>=0)unlockModalLocks();
 startGuard();
 if(window.__axDc&&window.__axDc.resync)window.__axDc.resync();
}
function appendCss(rule){
 if(!rule)return;
 applyCss(curCss?(curCss+'\n'+rule):rule);
}
function queryAny(sel){
 if(!sel)return [];
 if(sel.indexOf('>>>')>=0){
  var parts=sel.split('>>>').map(function(x){return x.trim();}).filter(Boolean);
  if(parts.length<2)return [];
  var roots=queryShadowTargets(parts);
  var out=[];
  for(var r=0;r<roots.length;r++){
   try{
    var found=roots[r].querySelectorAll(parts[parts.length-1]);
    for(var j=0;j<found.length&&out.length<12;j++)out.push(found[j]);
   }catch(e){}
  }
  return out;
 }
 try{return Array.prototype.slice.call(document.querySelectorAll(sel),0,12);}catch(e){return [];}
}
function revealSel(sel){
 try{
  if(!sel)return;
  var sels=sel.split(',').map(function(x){return x.trim();}).filter(Boolean);
  var els=[];
  for(var s=0;s<sels.length;s++){
   var f=queryAny(sels[s]);
   for(var k=0;k<f.length&&els.length<12;k++)els.push(f[k]);
  }
  if(!els.length)return;
  if(!document.getElementById(RSID)){
   var rs=document.createElement('style');rs.id=RSID;
   rs.textContent='@keyframes axRevPop{0%{opacity:0;transform:scale(0.955) translateY(4px);filter:blur(3px) brightness(1.35);outline:2px solid rgba(180,224,255,0.85);}65%{opacity:1;transform:scale(1.008) translateY(0);filter:blur(0px) brightness(1.05);outline:2px solid rgba(10,132,255,0.35);}100%{opacity:1;transform:scale(1);filter:blur(0px) brightness(1);outline:2px solid transparent;}}.ax-dc-rev{animation:axRevPop 320ms cubic-bezier(0.22,1,0.36,1) both!important;}';
   (document.head||document.documentElement).appendChild(rs);
  }
  for(var i=0;i<els.length;i++){
   var el=els[i];
   el.classList.remove('ax-dc-rev');
   void el.offsetWidth;
   el.classList.add('ax-dc-rev');
   (function(t){setTimeout(function(){try{t.classList.remove('ax-dc-rev');}catch(e){}},360);})(el);
  }
  if(window.__axDc&&window.__axDc.resync)window.__axDc.resync();
 }catch(e){}
}
function ensureStyle(){
 if(!curCss)return;
 if(!document.getElementById(SID))applyCss(curCss);
 else{
  if(shadowRules.length)applyShadowRules();
  if(curCss.indexOf('/*AX_MODAL*/')>=0)unlockModalLocks();
 }
}
window.__axHideApply=applyCss;
window.__axHideAppend=appendCss;
window.__axHideReveal=revealSel;
var API=window.AurexHide;
if(API&&typeof API.css==='function'){
 var initial=API.css(location.hostname||'');
 if(initial){
  curCss=initial;
  if(document.documentElement){applyCss(initial);}
  else{
   var mo=new MutationObserver(function(){if(document.documentElement){mo.disconnect();applyCss(initial);}});
   mo.observe(document,{childList:true});
  }
 }
}
}catch(e){}})();""";

  static const String pickerJs = r"""(function(){try{
if(window!==window.top)return;
if(window.__axDc&&window.__axDc.active)return;
var API=window.AurexHide;
var ROOT_ID='aurex-dc-root',DOC_ID='aurex-dc-doc',SHIELD_ID='aurex-dc-shield',ST_ID='aurex-dc-style';
var INLINE_TAGS={SPAN:1,B:1,I:1,EM:1,STRONG:1,SMALL:1,SUB:1,SUP:1,MARK:1,LABEL:1,SVG:1,PATH:1,G:1,CIRCLE:1,RECT:1,LINE:1,POLYGON:1,USE:1,PICTURE:1,SOURCE:1,FONT:1,ABBR:1,TIME:1,CODE:1,'YT-FORMATTED-STRING':1,'YT-ICON':1,'TP-YT-IRON-ICON':1,'IRON-ICON':1,'C3-ICON':1};
var INTERACTIVE_TAGS={BUTTON:1,A:1,INPUT:1,SELECT:1,TEXTAREA:1};
var INTERACTIVE_ROLES={button:1,link:1,tab:1,menuitem:1,'switch':1,checkbox:1,radio:1};
var BUTTON_HOST_TAGS={'YT-BUTTON-RENDERER':1,'YTM-BUTTON-RENDERER':1,'YTMUSIC-BUTTON-RENDERER':1,'TP-YT-PAPER-BUTTON':1,'YT-SPEC-BUTTON-SHAPE-NEXT':1,'YT-ICON-BUTTON':1,'YTMUSIC-OPEN-APP-BUTTON':1,'YTM-OPEN-APP-BUTTON':1};
var DECORATIVE_TAGS={'YT-SPEC-TOUCH-FEEDBACK-SHAPE':1,'TP-YT-PAPER-RIPPLE':1,'YT-INTERACTION':1};
var SEMANTIC_TAGS={ARTICLE:1,ASIDE:1,HEADER:1,FOOTER:1,NAV:1,SECTION:1,DIALOG:1,FORM:1,IFRAME:1,TABLE:1,FIGURE:1};
var PROTECTED_TAGS={HTML:1,BODY:1,HEAD:1,MAIN:1,SCRIPT:1,STYLE:1,NOSCRIPT:1,'YTM-APP':1,'YTD-APP':1,'YTMUSIC-APP':1,'YTMUSIC-APP-LAYOUT':1,'YTMUSIC-BROWSE-RESPONSE':1,'YTD-BROWSE':1,'YTM-BROWSE':1};
var PROTECTED_IDS={app:1,root:1,'__next':1,'__nuxt':1,content:1,page:1,'page-manager':1,'ytd-app':1};
var GENERIC_CUSTOM_TAGS={'yt-button-renderer':1,'yt-icon-button':1,'tp-yt-paper-button':1,'ytm-button-renderer':1,'ytmusic-button-renderer':1,'yt-formatted-string':1,'yt-icon':1,'tp-yt-iron-icon':1,'iron-icon':1,'yt-spec-button-shape-next':1,'yt-spec-touch-feedback-shape':1,'yt-img-shadow':1,'yt-interaction':1,'tp-yt-paper-ripple':1,'tp-yt-paper-item':1};
var NOISE_CLS=/^(?:css|sc|jsx|styled|emotion|chakra|mui|ant|tw|svelte|ng|vue|ember|react|js|is|has|active|open|show|visible|focus|hover|selected|animate|fade|slide|col|row|flex|grid|block|inline|hidden|relative|absolute|fixed|sticky|d-|w-|h-|min-|max-|p-|px-|py-|pt-|pb-|pl-|pr-|m-|mx-|my-|mt-|mb-|ml-|mr-|text-|bg-|border-|rounded|shadow|z-|top-|bottom-|left-|right-|inset-|gap-|space-|items-|justify-|self-|place-|overflow-|transition|duration|ease|opacity|scale|translate|rotate|cursor|select|pointer|font-|leading-|tracking-|sm:|md:|lg:|xl:|2xl:|dark:|hover:|focus:|active:|group-|peer-|style-scope|yt-spec|x[a-z0-9]{5,}$|_[a-z0-9]{4,}|[a-z]{1,2}-[a-z0-9]{5,})/i;
var NOISE_ID=/^(?:ember|react|mui|radix|headlessui|select2|jQuery|yui|ext-gen|:r[0-9a-z]+:|\d+$|[a-f0-9-]{16,}$|[a-z0-9]{20,}$)/i;
var DYNAMIC_PREFIX_RE=/^((?:div-gpt-ad|google_ads_iframe|aswift|taboola|outbrain|mgid|revcontent|ad-slot|ad_slot|ad-container|ad_container|dfp-ad|gpt-ad)[-_][a-z_-]*)[0-9a-f_-]{3,}$/i;
var MODAL_HINT_RE=/modal|popup|popover|overlay|backdrop|cookie|consent|gdpr|onetrust|didomi|cmp-|paywall|regwall|login-wall|newsletter|interstitial|dialog|drawer|toast/i;

var selected=null,childStack=[],touchStartX=0,touchStartY=0,lastTapX=0,lastTapY=0;
var touchMoved=false,suppressUntil=0,rafSync=0,animTimer=0,trackMode='doc',resizeObs=null,pickerAdopted=null,pendingStop=false;
var origWinOpen=window.open;
try{window.open=function(){return null;};}catch(e){}

function isOwnUi(node){
 if(!node||node.nodeType!==1)return false;
 if(node.id===ROOT_ID||node.id===DOC_ID||node.id===SHIELD_ID)return true;
 if(node.hasAttribute&&node.hasAttribute('data-ax-d'))return true;
 return !!(node.closest&&(node.closest('#'+ROOT_ID)||node.closest('#'+DOC_ID)||node.closest('#'+SHIELD_ID)));
}
function isInteractiveEl(el){
 if(!el||el.nodeType!==1)return false;
 if(INTERACTIVE_TAGS[el.tagName]||BUTTON_HOST_TAGS[el.tagName])return true;
 var role=(el.getAttribute('role')||'').toLowerCase();
 return !!INTERACTIVE_ROLES[role];
}
function isDecorativeNode(el){
 if(!el||el.nodeType!==1)return false;
 if(DECORATIVE_TAGS[el.tagName])return true;
 var cls=typeof el.className==='string'?el.className:'';
 if(/touch-feedback|paper-ripple|ink-ripple|mat-ripple|MuiTouchRipple/i.test(cls))return true;
 return false;
}
function isSemantic(el){
 if(!el||el.nodeType!==1)return false;
 var tg=el.tagName||'';
 return !!SEMANTIC_TAGS[tg]||tg.indexOf('-')>0;
}
function getViewport(){
 var vv=window.visualViewport;
 if(vv&&vv.width>0&&vv.height>0){
  return {l:vv.offsetLeft||0,t:vv.offsetTop||0,w:vv.width,h:vv.height};
 }
 return {l:0,t:0,w:window.innerWidth||360,h:window.innerHeight||740};
}
function parentAcross(el){
 if(!el)return null;
 if(el.parentElement)return el.parentElement;
 var rn=el.getRootNode&&el.getRootNode();
 if(rn&&rn.host&&rn.host.nodeType===1)return rn.host;
 return null;
}
function detectTrackMode(el){
 try{
  var cur=el,steps=0;
  while(cur&&cur.nodeType===1&&cur!==document.documentElement&&steps++<20){
   if(cur.tagName==='DIALOG'||(cur.hasAttribute&&cur.hasAttribute('popover')))return 'fixed';
   var cs=getComputedStyle(cur);
   if(cs.position==='fixed')return 'fixed';
   if(cs.position==='sticky')return 'track';
   if(cur!==document.body){
    var oy=cs.overflowY;
    if((oy==='auto'||oy==='scroll'||oy==='overlay')&&cur.scrollHeight>cur.clientHeight+4)return 'track';
   }
   cur=parentAcross(cur);
  }
 }catch(e){}
 return 'doc';
}

function escCss(s){
 if(window.CSS&&typeof CSS.escape==='function')return CSS.escape(s);
 return String(s).replace(/([^\w-])/g,'\\$1');
}

function hasAppChromeInside(el){
 try{
  if(!el||!el.querySelector)return false;
  return !!el.querySelector('main,ytmusic-browse-response,ytd-page-manager,ytd-rich-grid-renderer,ytmusic-nav-bar,ytm-mobile-topbar-renderer');
 }catch(e){return false;}
}

function isExplicitOverlay(el){
 if(!el||el.nodeType!==1)return false;
 var tag=el.tagName||'';
 if(tag==='DIALOG')return true;
 if(el.hasAttribute&&el.hasAttribute('popover'))return true;
 var role=(el.getAttribute('role')||'').toLowerCase();
 if(role==='dialog'||role==='alertdialog')return true;
 if(el.getAttribute&&el.getAttribute('aria-modal')==='true')return true;
 var meta=((el.id||'')+' '+(typeof el.className==='string'?el.className:'')).toLowerCase();
 if(MODAL_HINT_RE.test(meta))return true;
 try{
  var cs=getComputedStyle(el);
  var zi=parseInt(cs.zIndex,10)||0;
  if((cs.position==='fixed'||(cs.position==='absolute'&&zi>=10))&&!hasAppChromeInside(el)){
   if(looksLikeScrim(el))return true;
   if(el.querySelector&&el.querySelector('dialog,[role="dialog"],[role="alertdialog"],[aria-modal="true"],form'))return true;
   if(zi>=20)return true;
  }
 }catch(e){}
 return false;
}

function isWholePage(el){
 if(!el||el===document.documentElement||el===document.body)return true;
 var tag=el.tagName||'';
 if(PROTECTED_TAGS[tag])return true;
 var idLower=(el.id||'').toLowerCase();
 if(idLower&&PROTECTED_IDS[idLower])return true;
 var r=el.getBoundingClientRect();
 var vw=window.innerWidth||360,vh=window.innerHeight||740;
 var docH=Math.max(vh,(document.documentElement.scrollHeight||vh));
 var cs=getComputedStyle(el);
 var zi=parseInt(cs.zIndex,10)||0;
 var isFloating=(cs.position==='fixed'||cs.position==='sticky'||(cs.position==='absolute'&&zi>=10));
 if(r.width>=vw*0.92&&r.height>=vh*0.86){
  if(hasAppChromeInside(el))return true;
  if(!isFloating&&r.height>=Math.max(vh*0.86,docH*0.65))return true;
  if(isFloating&&!isExplicitOverlay(el))return true;
 }
 return false;
}

function isModalLike(el){
 try{
  if(!el||el.nodeType!==1)return false;
  if(isWholePage(el))return false;
  var tag=el.tagName||'';
  if(tag==='BUTTON'||tag==='A'||tag==='INPUT'||tag==='SELECT'||tag==='TEXTAREA'||tag==='HEADER'||tag==='NAV'||tag==='FOOTER')return false;
  var role=(el.getAttribute('role')||'').toLowerCase();
  if(role==='banner'||role==='navigation'||role==='button'||role==='link'||role==='tab'||role==='tablist')return false;
  var r=el.getBoundingClientRect();
  if(tag==='DIALOG'||role==='dialog'||role==='alertdialog'||(el.hasAttribute&&el.hasAttribute('popover')))return true;
  if(r.width<140||r.height<80)return false;
  var cs=getComputedStyle(el);
  var cls=(typeof el.className==='string'?el.className:'')+' '+(el.id||'');
  if(MODAL_HINT_RE.test(cls))return true;
  if(cs.position==='fixed'&&r.width>=160&&r.height>=90){
   // Exclude fixed top/bottom app navigation bars
   if(r.width>=((window.innerWidth||360)*0.88)&&r.height<110&&(r.top<=8||r.bottom>=(window.innerHeight||740)-8)){
    return false;
   }
   return true;
  }
 }catch(e){}
 return false;
}

function sameRect(a,b){
 return Math.abs(a.left-b.left)<=3&&Math.abs(a.top-b.top)<=3&&Math.abs(a.width-b.width)<=4&&Math.abs(a.height-b.height)<=4;
}

function snapCandidate(raw){
 var el=raw;
 if(!el||el.nodeType!==1)return null;
 if(isOwnUi(el))return null;
 // Climb out of decorative ripple/feedback overlays first
 var dGuard=0;
 while(el&&isDecorativeNode(el)&&dGuard++<5){
  var dp=parentAcross(el);
  if(!dp||isWholePage(dp))break;
  el=dp;
 }
 var guard=0;
 while(el&&guard++<8){
  var tag=el.tagName;
  if(tag==='IFRAME'||tag==='VIDEO'||tag==='DIALOG')break;
  var p=parentAcross(el);
  if(!p||p===document.body||p===document.documentElement||isWholePage(p))break;
  if(isInteractiveEl(el)){
   // If a tight custom button host (e.g. yt-button-renderer) wraps this exact button/link, snap to it once and stop
   var er=el.getBoundingClientRect(),pr=p.getBoundingClientRect();
   if(BUTTON_HOST_TAGS[p.tagName]&&Math.abs(pr.width-er.width)<=16&&Math.abs(pr.height-er.height)<=14){
    el=p;
   }
   break;
  }
  var r=el.getBoundingClientRect();
  var cs=getComputedStyle(el);
  var tiny=(r.width<28&&r.height<28);
  var isInline=!!INLINE_TAGS[tag]||cs.display==='contents';
  var insideInteractive=(isInteractiveEl(p)&&(p.getBoundingClientRect().width<=Math.max(r.width*2.4,240))&&(p.getBoundingClientRect().height<=Math.max(r.height*2.4,84)));
  var singleChildImg=(tag==='IMG'&&p.tagName==='A'&&p.children&&p.children.length<=2);
  if(isInline||tiny||insideInteractive||singleChildImg){
   el=p;
  }else break;
 }
 if(!el||isWholePage(el))return null;
 var r0=el.getBoundingClientRect();
 if(r0.width<6||r0.height<6)return null;
 return el;
}

function findNextParent(el){
 var p=parentAcross(el);
 if(!p)return null;
 var origR=el.getBoundingClientRect();
 var lastGood=null,hops=0;
 while(p&&!isWholePage(p)&&hops++<14){
  var pcs=getComputedStyle(p);
  var pr=p.getBoundingClientRect();
  if(pcs.display==='contents'||pr.width<6||pr.height<6){p=parentAcross(p);continue;}
  lastGood=p;
  if(!sameRect(origR,pr))return p;
  if(isSemantic(p)||(p.id&&!NOISE_ID.test(p.id)))return p;
  p=parentAcross(p);
 }
 return lastGood;
}

function findBestChild(el){
 if(!el||!el.children||!el.children.length)return null;
 var origR=el.getBoundingClientRect();
 var cur=el,hops=0;
 while(cur&&cur.children&&cur.children.length&&hops++<7){
  var visKids=[];
  for(var i=0;i<cur.children.length&&i<80;i++){
   var c=cur.children[i];
   if(!c||c.nodeType!==1||isOwnUi(c))continue;
   var tg=c.tagName;
   if(tg==='SCRIPT'||tg==='STYLE'||tg==='NOSCRIPT'||tg==='LINK'||tg==='META'||tg==='TEMPLATE')continue;
   var cs=getComputedStyle(c);
   if(cs.display==='none'||cs.visibility==='hidden'||parseFloat(cs.opacity)===0)continue;
   if(cs.display==='contents'&&c.children&&c.children.length){
    for(var gc=0;gc<c.children.length&&gc<12;gc++){
     var g=c.children[gc];
     if(!g||g.nodeType!==1||isOwnUi(g))continue;
     var gr=g.getBoundingClientRect();
     if(gr.width>=10&&gr.height>=10)visKids.push({el:g,r:gr});
    }
    continue;
   }
   var cr=c.getBoundingClientRect();
   if(cr.width<10||cr.height<10)continue;
   visKids.push({el:c,r:cr});
  }
  if(!visKids.length)return (cur!==el)?cur:null;
  if(visKids.length===1&&sameRect(origR,visKids[0].r)&&visKids[0].el.children&&visKids[0].el.children.length>0){
   cur=visKids[0].el;
   continue;
  }
  var hit=null,hitArea=Infinity;
  for(var j=0;j<visKids.length;j++){
   var kr=visKids[j].r;
   if(lastTapX>=kr.left&&lastTapX<=kr.right&&lastTapY>=kr.top&&lastTapY<=kr.bottom){
    var a=kr.width*kr.height;
    if(a<hitArea){hitArea=a;hit=visKids[j].el;}
   }
  }
  if(hit)return hit;
  var best=visKids[0].el,bestA=visKids[0].r.width*visKids[0].r.height;
  for(var k=1;k<visKids.length;k++){
   var ka=visKids[k].r.width*visKids[k].r.height;
   if(ka>bestA){bestA=ka;best=visKids[k].el;}
  }
  return best;
 }
 return (cur!==el)?cur:null;
}

function friendlyLabel(el){
 if(!el)return 'Hidden item';
 var tag=el.tagName.toLowerCase();
 var aria=(el.getAttribute('aria-label')||'').trim();
 var role=(el.getAttribute('role')||'').toLowerCase();
 var rawMeta=(tag+' '+(el.id||'')+' '+(typeof el.className==='string'?el.className:'')).toLowerCase();
 if(/reel-shelf|shorts-shelf|ytm-reel|ytd-reel/.test(rawMeta))return 'Shorts shelf';
 if(/pivot-bar/.test(rawMeta))return 'Bottom navigation';
 if(/chip-cloud/.test(rawMeta))return 'Filter chips';
 if(/cookie|consent|gdpr|onetrust|didomi|privacy-banner|cc-window|cmp/.test(rawMeta))return 'Cookie banner';
 if(/newsletter|subscribe|signup|sign-up|mailchimp/.test(rawMeta))return 'Newsletter prompt';
 if(/paywall|regwall|login-wall|gate|membership|tp-modal/.test(rawMeta))return 'Paywall overlay';
 if(tag==='dialog'||role==='dialog'||role==='alertdialog'||(el.hasAttribute&&el.hasAttribute('popover'))||/modal|popup|popover|interstitial/.test(rawMeta))return 'Popup window';
 if(/chat|intercom|drift|zendesk|crisp|messenger|support-widget/.test(rawMeta))return 'Chat widget';
 if(/ad-|ads-|_ad_|advert|sponsor|promo|banner|taboola|outbrain|gpt-ad|aswift|statement-banner/.test(rawMeta))return 'Banner / Ad';
 if(tag==='iframe')return 'Embedded frame';
 if(tag==='aside'||/sidebar/.test(rawMeta))return 'Sidebar';
 if(tag==='header'||role==='banner'||/topbar|nav-bar/.test(rawMeta))return 'Header bar';
 if(tag==='footer'||role==='contentinfo')return 'Footer section';
 if(tag==='nav'||role==='navigation')return 'Navigation bar';
 if(isInteractiveEl(el)){
  if(aria&&aria.length<=28)return aria;
  var txt=((el.innerText||el.textContent||'').trim().replace(/\s+/g,' '));
  if(txt.length>=2&&txt.length<=26)return txt;
  return (tag==='a'||role==='link')?'Link':'Button';
 }
 if(tag==='video'||tag==='img')return tag==='video'?'Video element':'Image';
 if(aria&&aria.length<=28)return aria;
 if(el.id&&!NOISE_ID.test(el.id)&&el.id.length<=26)return '#'+el.id;
 var cls=typeof el.className==='string'?el.className.trim().split(/\s+/).filter(function(c){return c.length>=3&&c.length<=24&&!NOISE_CLS.test(c);}):[];
 if(cls.length)return tag+'.'+cls[0];
 return tag.indexOf('-')>0?tag:(tag.toUpperCase()+' block');
}

function isUniqueIn(root,sel,target){
 try{
  var m=root.querySelectorAll(sel);
  return m.length===1&&m[0]===target;
 }catch(e){return false;}
}

function stableClasses(el,maxN){
 if(!el||typeof el.className!=='string')return [];
 return el.className.trim().split(/\s+/).filter(function(c){
  if(c.length<3||c.length>38)return false;
  if(/\d{4,}/.test(c)||/[0-9][a-z][0-9][a-z]/i.test(c))return false;
  if(NOISE_CLS.test(c))return false;
  return true;
 }).slice(0,maxN||3);
}

var STABLE_ATTRS=['data-testid','data-test','data-cy','data-qa','data-component','data-module','data-ad-slot','data-slot','data-widget','data-banner','data-section','data-modal','data-popup','data-overlay','data-dialog','data-cookie','data-consent','data-ad','data-ad-unit','data-zone','aria-modal','aria-labelledby','aria-label','name','title','role'];
function stableAttrSel(root,el){
 var tag=el.tagName.toLowerCase();
 for(var ai=0;ai<STABLE_ATTRS.length;ai++){
  var av=el.getAttribute(STABLE_ATTRS[ai]);
  if(av&&av.length>1&&av.length<=72&&av.indexOf('"')<0&&av.indexOf('\n')<0&&av.indexOf('/*')<0&&av.indexOf('*/')<0){
   var aSel=tag+'['+STABLE_ATTRS[ai]+'="'+av.replace(/\\/g,'\\\\')+'"]';
   if(isUniqueIn(root,aSel,el))return aSel;
  }
 }
 if(tag==='a'){
  var href=(el.getAttribute('href')||'').trim();
  if(href&&href.length>=3&&href.length<=120&&href.indexOf('"')<0&&href.indexOf('javascript:')!==0){
   var cleanHref=href.split('?')[0].split('#')[0];
   if(cleanHref.length>=3&&cleanHref!=='/'){
    var hSel='a[href^="'+cleanHref.replace(/\\/g,'\\\\')+'"]';
    if(isUniqueIn(root,hSel,el))return hSel;
   }
  }
 }
 return '';
}

function strictStructuralSel(el,root){
 var fb=[],fc=el,fd=0;
 while(fc&&fc.nodeType===1&&fc!==document.documentElement&&fd++<40){
  if(fc===document.body){fb.unshift('body');break;}
  var ft=fc.tagName.toLowerCase();
  if(fc.id&&fc.id.length<=64&&!NOISE_ID.test(fc.id)&&!/\d{5,}/.test(fc.id)&&!PROTECTED_IDS[fc.id.toLowerCase()]){
   var aid='#'+escCss(fc.id);
   if(isUniqueIn(root,aid,fc)){
    fb.unshift(aid);
    var acand=fb.join(' > ');
    if(isUniqueIn(root,acand,el))return acand;
    break;
   }
  }
  var fp=fc.parentElement;
  var fkids=fp?fp.children:(fc.parentNode===root?root.children:null);
  var fidx=0;
  if(fkids){
   for(var fi=0;fi<fkids.length;fi++){if(fkids[fi]===fc){fidx=fi+1;break;}}
  }
  fb.unshift(fidx>0?(ft+':nth-child('+fidx+')'):ft);
  var fcand=fb.join(' > ');
  if(isUniqueIn(root,fcand,el))return fcand;
  fc=fp;
 }
 var fbFull=fb.join(' > ');
 try{if(fbFull&&isUniqueIn(root,fbFull,el))return fbFull;}catch(e){}
 return '';
}

function genInRoot(el,root){
 if(!el||el===document.body||el===document.documentElement||isWholePage(el))return '';
 var tag=el.tagName.toLowerCase();
 if(el.id){
  var dm=el.id.match(DYNAMIC_PREFIX_RE);
  if(dm&&dm[1]&&dm[1].length>=6){
   var pSel=tag+'[id^="'+dm[1].replace(/\\/g,'\\\\')+'"]';
   try{
    var pm=root.querySelectorAll(pSel);
    var safeAll=pm.length>=1&&pm.length<=4;
    for(var pi=0;safeAll&&pi<pm.length;pi++){if(isWholePage(pm[pi]))safeAll=false;}
    if(safeAll)return pSel;
   }catch(e){}
  }
 }
 if(el.id&&el.id.length<=64&&!NOISE_ID.test(el.id)&&!/\d{5,}/.test(el.id)&&!PROTECTED_IDS[el.id.toLowerCase()]){
  var idSel='#'+escCss(el.id);
  if(isUniqueIn(root,idSel,el))return idSel;
 }
 if(tag.indexOf('-')>0&&!GENERIC_CUSTOM_TAGS[tag]&&isUniqueIn(root,tag,el))return tag;
 var aSel=stableAttrSel(root,el);
 if(aSel)return aSel;
 if(tag==='iframe'){
  var isrc=el.getAttribute('src')||'';
  try{
   if(isrc&&/^https?:\/\//i.test(isrc)){
    var u=new URL(isrc);
    var srcSel='iframe[src^="'+u.origin.replace(/\\/g,'\\\\')+'"]';
    var sm=root.querySelectorAll(srcSel);
    if(sm.length===1&&sm[0]===el)return srcSel;
   }
  }catch(e){}
  var ititle=el.getAttribute('title')||'';
  if(ititle&&ititle.length>1&&ititle.length<=72&&ititle.indexOf('"')<0){
   var tSel='iframe[title="'+ititle.replace(/\\/g,'\\\\')+'"]';
   if(isUniqueIn(root,tSel,el))return tSel;
  }
  var iname=el.getAttribute('name')||'';
  if(iname&&iname.length>1&&iname.length<=72&&iname.indexOf('"')<0){
   var nSel='iframe[name="'+iname.replace(/\\/g,'\\\\')+'"]';
   if(isUniqueIn(root,nSel,el))return nSel;
  }
 }
 var goodCls=stableClasses(el,3);
 if(goodCls.length){
  for(var ci=1;ci<=goodCls.length;ci++){
   var cSel=tag+'.'+goodCls.slice(0,ci).map(escCss).join('.');
   if(isUniqueIn(root,cSel,el))return cSel;
  }
 }
 var parts=[],cur=el,depth=0;
 while(cur&&cur.nodeType===1&&cur!==document.documentElement&&depth++<28){
  var t=cur.tagName.toLowerCase();
  if(cur===document.body){parts.unshift('body');break;}
  if(cur.id&&cur.id.length<=64&&!NOISE_ID.test(cur.id)&&!/\d{5,}/.test(cur.id)&&!PROTECTED_IDS[cur.id.toLowerCase()]){
   var ancId='#'+escCss(cur.id);
   if(isUniqueIn(root,ancId,cur)){parts.unshift(ancId);break;}
  }
  if(t.indexOf('-')>0&&!GENERIC_CUSTOM_TAGS[t]&&isUniqueIn(root,t,cur)){parts.unshift(t);break;}
  if(cur!==el){
   var ancAttr=stableAttrSel(root,cur);
   if(ancAttr){parts.unshift(ancAttr);var candA=parts.join(' > ');if(isUniqueIn(root,candA,el))return candA;break;}
  }
  var seg=t;
  var cList=stableClasses(cur,1);
  if(cList.length)seg+='.'+escCss(cList[0]);
  var parent=cur.parentElement;
  if(parent){
   var same=0,idx=0,kids=parent.children;
   for(var k=0;k<kids.length;k++){
    if(kids[k].tagName===cur.tagName){same++;if(kids[k]===cur)idx=same;}
   }
   if(same>1&&idx>0)seg+=':nth-of-type('+idx+')';
  }else if(cur.parentNode===root&&root!==document){
   var sKids=root.children||[],sSame=0,sIdx=0;
   for(var sk=0;sk<sKids.length;sk++){
    if(sKids[sk].tagName===cur.tagName){sSame++;if(sKids[sk]===cur)sIdx=sSame;}
   }
   if(sSame>1&&sIdx>0)seg+=':nth-of-type('+sIdx+')';
  }
  parts.unshift(seg);
  var cand=parts.join(' > ');
  if(isUniqueIn(root,cand,el))return cand;
  cur=parent;
 }
 var full=parts.join(' > ');
 try{if(full&&isUniqueIn(root,full,el))return full;}catch(e){}
 return strictStructuralSel(el,root);
}

function genSelector(el){
 if(!el||el===document.body||el===document.documentElement||isWholePage(el))return '';
 var chain=[],cur=el,hops=0;
 while(cur&&hops++<4){
  var rn=cur.getRootNode?cur.getRootNode():document;
  if(rn&&rn!==document&&rn.host&&rn.host.nodeType===1){
   var inner=genInRoot(cur,rn)||strictStructuralSel(cur,rn);
   if(!inner)return '';
   chain.unshift(inner);
   cur=rn.host;
  }else{
   var topSel=genInRoot(cur,document)||strictStructuralSel(cur,document);
   if(!topSel)return '';
   chain.unshift(topSel);
   break;
  }
 }
 return chain.join(' >>> ');
}

function looksLikeScrim(c){
 try{
  if(!c||c.nodeType!==1)return false;
  var cs=getComputedStyle(c);
  if(cs.position!=='fixed'&&cs.position!=='absolute')return false;
  var vw=window.innerWidth||360,vh=window.innerHeight||740;
  var r=c.getBoundingClientRect();
  if(r.width<vw*0.84||r.height<vh*0.84)return false;
  if((c.textContent||'').trim().length>=16)return false;
  if(c.querySelector&&c.querySelector('main,header,nav,article,section,img,video,form,ul,table'))return false;
  var bg=cs.backgroundColor||'';
  var hasBlur=(cs.backdropFilter&&cs.backdropFilter!=='none')||(cs.webkitBackdropFilter&&cs.webkitBackdropFilter!=='none');
  if(hasBlur)return true;
  var m=bg.match(/rgba?\(([^)]+)\)/i);
  if(m){
   var parts=m[1].split(',').map(function(x){return parseFloat(x.trim());});
   if(parts.length>=4){
    return parts[3]>=0.08&&parts[3]<=0.96;
   }
   return parts.length===3;
  }
  return false;
 }catch(e){return false;}
}

function findPairedBackdrop(el){
 try{
  if(!el||!isModalLike(el))return null;
  var vw=window.innerWidth||360,vh=window.innerHeight||740;
  var candList=[];
  if(el.previousElementSibling)candList.push(el.previousElementSibling);
  if(el.nextElementSibling)candList.push(el.nextElementSibling);
  if(el.parentElement&&el.parentElement!==document.body){
   var visCount=0,pk=el.parentElement.children;
   for(var vi=0;vi<pk.length&&vi<12;vi++){
    var kr=pk[vi].getBoundingClientRect();
    if(kr.width>2&&kr.height>2)visCount++;
   }
   if(visCount<=2){
    var pr=el.parentElement.getBoundingClientRect();
    var pcs=getComputedStyle(el.parentElement);
    if((pcs.position==='fixed'||pcs.position==='absolute')&&pr.width>=vw*0.86&&pr.height>=vh*0.86&&
       !hasAppChromeInside(el.parentElement)&&!isWholePage(el.parentElement)){
     return el.parentElement;
    }
   }
  }
  for(var i=0;i<candList.length;i++){
   var c=candList[i];if(!c||isOwnUi(c))continue;
   if(looksLikeScrim(c))return c;
  }
  var bKids=document.body?document.body.children:[];
  for(var bi=0;bi<bKids.length&&bi<40;bi++){
   var bc=bKids[bi];
   if(!bc||bc===el||bc.contains(el)||isOwnUi(bc))continue;
   if(looksLikeScrim(bc))return bc;
  }
 }catch(e){}
 return null;
}

function verifySafeSelector(sel,expectedTarget){
 if(!sel)return false;
 try{
  if(sel.indexOf('>>>')>=0){
   var parts=sel.split('>>>').map(function(x){return x.trim();}).filter(Boolean);
   if(parts.length<2||parts.length>4)return false;
   var roots=[document];
   for(var pi=0;pi<parts.length-1;pi++){
    var next=[];
    for(var ri=0;ri<roots.length;ri++){
     var hosts=roots[ri].querySelectorAll(parts[pi]);
     for(var hi=0;hi<hosts.length&&hi<20;hi++){
      if(hosts[hi]&&hosts[hi].shadowRoot)next.push(hosts[hi].shadowRoot);
     }
    }
    roots=next;
    if(!roots.length)return false;
   }
   var total=0;
   for(var ti=0;ti<roots.length;ti++){
    var found=roots[ti].querySelectorAll(parts[parts.length-1]);
    for(var fi=0;fi<found.length;fi++){
     if(isWholePage(found[fi]))return false;
     total++;
    }
   }
   return total>=1&&total<=4;
  }
  var matches=document.querySelectorAll(sel);
  if(!matches.length)return false;
  for(var i=0;i<matches.length;i++){
   var m=matches[i];
   if(isWholePage(m))return false;
   if(expectedTarget&&m!==expectedTarget&&hasAppChromeInside(m))return false;
  }
  return matches.length<=4;
 }catch(e){return false;}
}

var pickerCssText=
 'iframe{pointer-events:none!important;}'+
 '#'+DOC_ID+'{position:absolute!important;top:0!important;left:0!important;width:0!important;height:0!important;overflow:visible!important;z-index:2147483647!important;pointer-events:none!important;}'+
 '#'+ROOT_ID+'{position:fixed!important;inset:0!important;top:0!important;left:0!important;right:0!important;bottom:0!important;margin:0!important;padding:0!important;border:0!important;background:transparent!important;width:100%!important;height:100%!important;max-width:none!important;max-height:none!important;z-index:2147483647!important;pointer-events:none!important;overflow:visible!important;display:block!important;visibility:visible!important;opacity:1!important;}'+
 '#'+ROOT_ID+'::backdrop{display:none!important;pointer-events:none!important;}'+
 '#ax-dc-box{top:0!important;left:0!important;pointer-events:none!important;box-sizing:border-box!important;border:2px solid #0A84FF!important;'+
 'background:rgba(10,132,255,0.14)!important;box-shadow:0 0 0 1px rgba(255,255,255,0.38),0 8px 24px rgba(10,132,255,0.28)!important;'+
 'transition:opacity 110ms ease!important;opacity:0;will-change:transform,width,height;}'+
 '#ax-dc-box.ax-dc-anim{transition:transform 175ms cubic-bezier(0.22,1,0.36,1),width 175ms cubic-bezier(0.22,1,0.36,1),height 175ms cubic-bezier(0.22,1,0.36,1),border-radius 150ms ease,opacity 110ms ease!important;}'+
 '#ax-dc-btn{top:0!important;left:0!important;z-index:2147483647!important;pointer-events:auto!important;display:none;align-items:center!important;justify-content:center!important;gap:7px!important;box-sizing:border-box!important;'+
 'margin:0!important;min-height:40px!important;padding:9px 20px!important;border-radius:999px!important;border:1px solid rgba(255,255,255,0.42)!important;'+
 'background:linear-gradient(180deg,#2E9EFF 0%,#0A84FF 100%)!important;color:#FFFFFF!important;filter:none!important;'+
 'font:600 14.5px/1 -apple-system,BlinkMacSystemFont,"SF Pro Text",Roboto,sans-serif!important;letter-spacing:0.1px!important;'+
 'box-shadow:inset 0 1px 0 rgba(255,255,255,0.42),0 10px 26px rgba(10,132,255,0.48),0 2px 8px rgba(0,0,0,0.28)!important;'+
 'transition:opacity 110ms ease!important;user-select:none!important;-webkit-user-select:none!important;-webkit-tap-highlight-color:transparent!important;cursor:pointer!important;white-space:nowrap!important;will-change:transform;}'+
 '#ax-dc-btn.ax-dc-press{opacity:0.86!important;}'+
 '#ax-dc-tag{top:0!important;left:0!important;z-index:2147483647!important;pointer-events:none!important;display:none;align-items:center!important;box-sizing:border-box!important;margin:0!important;padding:4px 9px!important;border-radius:999px!important;border:1px solid rgba(255,255,255,0.22)!important;background:rgba(20,24,32,0.88)!important;color:#FFFFFF!important;filter:none!important;font:600 11px/1 -apple-system,BlinkMacSystemFont,"SF Pro Text",Roboto,sans-serif!important;letter-spacing:0.15px!important;max-width:170px!important;overflow:hidden!important;text-overflow:ellipsis!important;white-space:nowrap!important;box-shadow:0 4px 12px rgba(0,0,0,0.32)!important;}'+
 '#ax-dc-cv{position:absolute!important;top:0!important;left:0!important;z-index:2147483647!important;pointer-events:none!important;display:block!important;visibility:visible!important;opacity:1!important;background:transparent!important;filter:none!important;}'+
 '@keyframes axGlassOut{0%{opacity:1;transform:scale(1) translateY(0);filter:blur(0px) brightness(1);}35%{opacity:0.74;transform:scale(0.965) translateY(-2px);filter:blur(2px) brightness(1.16);}100%{opacity:0;transform:scale(0.90) translateY(-8px);filter:blur(8px) brightness(1.24);}}'+
 '.ax-dc-snap{animation:axGlassOut 340ms cubic-bezier(0.22,1,0.36,1) forwards!important;pointer-events:none!important;}';

var st=document.createElement('style');
st.id=ST_ID;
st.textContent=pickerCssText;
(document.head||document.documentElement).appendChild(st);
if(typeof CSSStyleSheet==='function'&&('adoptedStyleSheets' in document)){
 try{
  pickerAdopted=new CSSStyleSheet();
  pickerAdopted.replaceSync(pickerCssText);
  document.adoptedStyleSheets=Array.prototype.concat.call([],Array.prototype.slice.call(document.adoptedStyleSheets),[pickerAdopted]);
 }catch(e){}
}

function setImp(el,props){
 for(var k in props){
  if(Object.prototype.hasOwnProperty.call(props,k)){
   try{el.style.setProperty(k,props[k],'important');}catch(e){}
  }
 }
}

var shield=document.createElement('div');shield.id=SHIELD_ID;shield.setAttribute('data-ax-d','1');
var docLayer=document.createElement('div');docLayer.id=DOC_ID;docLayer.setAttribute('data-ax-d','1');
var root=document.createElement('div');root.id=ROOT_ID;root.setAttribute('data-ax-d','1');
var box=document.createElement('div');box.id='ax-dc-box';box.setAttribute('data-ax-d','1');
var tagEl=document.createElement('div');tagEl.id='ax-dc-tag';tagEl.setAttribute('data-ax-d','1');
var btn=document.createElement('button');btn.id='ax-dc-btn';btn.type='button';btn.setAttribute('data-ax-d','1');
var SVG_NS='http://www.w3.org/2000/svg';
var eyeSvg=document.createElementNS(SVG_NS,'svg');
eyeSvg.setAttribute('data-ax-d','1');
eyeSvg.setAttribute('width','15');eyeSvg.setAttribute('height','15');
eyeSvg.setAttribute('viewBox','0 0 24 24');eyeSvg.setAttribute('fill','none');
eyeSvg.setAttribute('stroke','currentColor');eyeSvg.setAttribute('stroke-width','2.2');
eyeSvg.setAttribute('stroke-linecap','round');eyeSvg.setAttribute('stroke-linejoin','round');
var ep1=document.createElementNS(SVG_NS,'path');ep1.setAttribute('d','M2.5 12s3.4-6.5 9.5-6.5S21.5 12 21.5 12s-3.4 6.5-9.5 6.5S2.5 12 2.5 12z');
var ec1=document.createElementNS(SVG_NS,'circle');ec1.setAttribute('cx','12');ec1.setAttribute('cy','12');ec1.setAttribute('r','3');
var ep2=document.createElementNS(SVG_NS,'path');ep2.setAttribute('d','M4.5 4.5l15 15');
eyeSvg.appendChild(ep1);eyeSvg.appendChild(ec1);eyeSvg.appendChild(ep2);
var btnTxt=document.createElement('span');btnTxt.setAttribute('data-ax-d','1');btnTxt.textContent='Hide';
btn.appendChild(eyeSvg);btn.appendChild(btnTxt);

var cv=document.createElement('canvas');cv.id='ax-dc-cv';cv.setAttribute('data-ax-d','1');
var ctx2d=null;

// Apply inline !important styles so strict CSP, Dark Web CSS, or aggressive site resets never hide our UI.
// Shield sits at max z-index BEFORE docLayer/root in DOM order so it intercepts all page taps (zero popups/navigations) while docLayer/root/btn remain above it and native scrolling continues smoothly.
setImp(shield,{position:'fixed',top:'0',left:'0',right:'0',bottom:'0',width:'100%',height:'100%',margin:'0',padding:'0',border:'0',background:'transparent','z-index':'2147483647','pointer-events':'auto','touch-action':'pan-x pan-y','-webkit-tap-highlight-color':'transparent','user-select':'none',display:'block',visibility:'visible',opacity:'1'});
setImp(docLayer,{position:'absolute',top:'0',left:'0',width:'0',height:'0',overflow:'visible','z-index':'2147483647','pointer-events':'none',display:'block',visibility:'visible',opacity:'1'});
setImp(root,{position:'fixed',top:'0',left:'0',right:'0',bottom:'0',width:'100%',height:'100%',margin:'0',padding:'0',border:'0',background:'transparent','z-index':'2147483647','pointer-events':'none',overflow:'visible',display:'block',visibility:'visible',opacity:'1'});
setImp(box,{top:'0',left:'0','pointer-events':'none','box-sizing':'border-box',border:'2px solid #0A84FF',background:'rgba(10,132,255,0.14)','box-shadow':'0 0 0 1px rgba(255,255,255,0.38), 0 8px 24px rgba(10,132,255,0.28)'});
setImp(tagEl,{position:'absolute',top:'0',left:'0','z-index':'2147483647','pointer-events':'none',display:'none','align-items':'center','box-sizing':'border-box',margin:'0',padding:'4px 9px','border-radius':'999px',border:'1px solid rgba(255,255,255,0.22)',background:'rgba(20,24,32,0.88)',color:'#FFFFFF',filter:'none',font:'600 11px/1 -apple-system,BlinkMacSystemFont,"SF Pro Text",Roboto,sans-serif','letter-spacing':'0.15px','max-width':'170px',overflow:'hidden','text-overflow':'ellipsis','white-space':'nowrap','box-shadow':'0 4px 12px rgba(0,0,0,0.32)'});
setImp(btn,{position:'absolute',top:'0',left:'0','z-index':'2147483647','pointer-events':'auto',display:'none','align-items':'center','justify-content':'center',gap:'7px','box-sizing':'border-box','min-height':'40px',padding:'9px 20px','border-radius':'999px',border:'1px solid rgba(255,255,255,0.42)',background:'linear-gradient(180deg, #2E9EFF 0%, #0A84FF 100%)',color:'#FFFFFF',filter:'none',font:'600 14.5px/1 -apple-system,BlinkMacSystemFont,"SF Pro Text",Roboto,sans-serif','letter-spacing':'0.1px','box-shadow':'inset 0 1px 0 rgba(255,255,255,0.42), 0 10px 26px rgba(10,132,255,0.48), 0 2px 8px rgba(0,0,0,0.28)','white-space':'nowrap','user-select':'none',margin:'0'});
setImp(btnTxt,{color:'#FFFFFF',background:'transparent',margin:'0',padding:'0',font:'inherit',display:'inline'});
setImp(eyeSvg,{color:'#FFFFFF',display:'block','flex-shrink':'0',background:'transparent'});
setImp(cv,{position:'absolute',top:'0',left:'0','z-index':'2147483647','pointer-events':'none',display:'block',visibility:'visible',opacity:'1',background:'transparent',filter:'none'});

docLayer.appendChild(box);
docLayer.appendChild(tagEl);
docLayer.appendChild(cv);
docLayer.appendChild(btn);
var hostEl=document.documentElement||document.body;
hostEl.appendChild(shield);
hostEl.appendChild(docLayer);
hostEl.appendChild(root);

function isTopLayerTarget(el){
 try{
  var cur=el,steps=0;
  while(cur&&cur.nodeType===1&&cur!==document.documentElement&&steps++<16){
   if(cur.tagName==='DIALOG'&&cur.open)return true;
   if(cur.hasAttribute&&cur.hasAttribute('popover')&&cur.matches&&cur.matches(':popover-open'))return true;
   cur=parentAcross(cur);
  }
 }catch(e){}
 return false;
}
function syncTopLayer(needTop){
 try{
  if(!needTop){
   if(root.hasAttribute('popover')){
    try{if(typeof root.hidePopover==='function'&&root.matches&&root.matches(':popover-open'))root.hidePopover();}catch(e0){}
    root.removeAttribute('popover');
   }
   setImp(root,{display:'block',visibility:'visible',opacity:'1'});
   return;
  }
  if(typeof root.showPopover==='function'){
   if(!root.hasAttribute('popover'))root.setAttribute('popover','manual');
   var isOpen=root.matches&&root.matches(':popover-open');
   if(isOpen&&typeof root.hidePopover==='function'){
    try{root.hidePopover();}catch(e1){}
    isOpen=false;
   }
   if(!isOpen)root.showPopover();
   // Guard: if WebView failed to open the popover, remove the attribute immediately so UA [popover]:not(:popover-open) never hides root.
   if(!(root.matches&&root.matches(':popover-open'))){
    root.removeAttribute('popover');
   }
  }
 }catch(e){
  try{root.removeAttribute('popover');}catch(e2){}
 }
 setImp(root,{display:'block',visibility:'visible',opacity:'1'});
}

var particles=[],pCount=0,veils=[],vCount=0,animRunning=false,btnVisible=false,btnTx='';
var GLASS_COLORS=['#FFFFFF','#FFFFFF','#EAF5FF','#CFEAFF','#A8D8FF'];
var reducedMotion=false;
try{reducedMotion=!!(window.matchMedia&&window.matchMedia('(prefers-reduced-motion: reduce)').matches);}catch(e){}

function sampleTintColors(el){
 var cols=[];
 try{
  var cs=getComputedStyle(el);
  var bg=cs.backgroundColor;
  if(bg&&bg!=='rgba(0, 0, 0, 0)'&&bg!=='transparent')cols.push(bg);
  if(cs.color&&cs.color!=='rgb(0, 0, 0)')cols.push(cs.color);
 }catch(e){}
 return cols;
}

function drawRoundedRectPath(ctx,x,y,w,h,r){
 var rad=Math.min(r,w*0.5,h*0.5);
 ctx.beginPath();
 ctx.moveTo(x+rad,y);
 ctx.lineTo(x+w-rad,y);
 ctx.quadraticCurveTo(x+w,y,x+w,y+rad);
 ctx.lineTo(x+w,y+h-rad);
 ctx.quadraticCurveTo(x+w,y+h,x+w-rad,y+h);
 ctx.lineTo(x+rad,y+h);
 ctx.quadraticCurveTo(x,y+h,x,y+h-rad);
 ctx.lineTo(x,y+rad);
 ctx.quadraticCurveTo(x,y,x+rad,y);
 ctx.closePath();
}

function syncCanvasViewport(cw,ch){
 try{
  var parentEl=cv.parentElement||docLayer;
  var po=parentEl.getBoundingClientRect();
  cv.style.setProperty('width',cw+'px','important');
  cv.style.setProperty('height',ch+'px','important');
  cv.style.setProperty('transform','translate3d('+(-po.left).toFixed(1)+'px,'+(-po.top).toFixed(1)+'px,0)','important');
 }catch(e){}
}

function spawnGlassDissolve(rect,el){
 try{
  var cvHost=(trackMode==='doc')?docLayer:root;
  if(cv.parentElement!==cvHost)cvHost.appendChild(cv);
  var dpr=Math.min(window.devicePixelRatio||1,2.2);
  var cw=window.innerWidth||360,ch=window.innerHeight||740;
  syncCanvasViewport(cw,ch);
  var tw=Math.round(cw*dpr),th=Math.round(ch*dpr);
  if(cv.width!==tw||cv.height!==th){cv.width=tw;cv.height=th;ctx2d=null;}
  if(!ctx2d)ctx2d=cv.getContext('2d');
  if(!ctx2d)return;
  var now=performance.now();
  var left=Math.max(0,rect.left),top=Math.max(0,rect.top);
  var rw=Math.min(cw-left,Math.max(20,rect.width)),rh=Math.min(ch-top,Math.max(20,rect.height));
  var brNum=12;
  try{
   var brRaw=parseFloat(getComputedStyle(el).borderRadius||'0');
   if(brRaw>0&&brRaw<48)brNum=brRaw;
  }catch(e){}

  // 1. Clean Liquid Glass veil bloom matching the element's silhouette
  var veil={x:left,y:top,w:rw,h:rh,r:brNum,t0:now,dur:reducedMotion?240:320};
  if(vCount<veils.length)veils[vCount++]=veil;
  else{veils.push(veil);vCount++;}

  // 2. Crisp luminous glass shards & mist particles lifting smoothly upward
  var tints=sampleTintColors(el);
  var area=Math.max(1,rw*rh);
  var count=reducedMotion?28:Math.min(110,Math.max(58,Math.round(Math.sqrt(area)*0.42)));
  var cx=left+rw*0.5,cy=top+rh*0.5;
  for(var i=0;i<count;i++){
   var fx=Math.random(),fy=Math.random();
   var px=left+fx*rw,py=top+fy*rh;
   var dx=(px-cx)/(rw*0.5||1),dy=(py-cy)/(rh*0.5||1);
   var delay=fx*85+Math.random()*(reducedMotion?40:75);
   var useTint=(tints.length>0&&Math.random()<0.34);
   var col=useTint?tints[i%tints.length]:GLASS_COLORS[i%GLASS_COLORS.length];
   var softGlow=(i%3===0);
   var p={
    x:px,y:py,
    vx:dx*(14+Math.random()*28)+12+Math.random()*24,
    vy:-22-Math.random()*48+dy*10,
    sz:softGlow?(2.8+Math.random()*2.2):(1.8+Math.random()*2.4),
    halo:softGlow,
    col:col,
    t0:now+delay,
    dur:(reducedMotion?280:400)+Math.random()*220
   };
   if(pCount<particles.length)particles[pCount++]=p;
   else{particles.push(p);pCount++;}
  }
  if(!animRunning){animRunning=true;requestAnimationFrame(stepParticles);}
 }catch(e){}
}

function stepParticles(now){
 if(!ctx2d){animRunning=false;pCount=0;vCount=0;return;}
 var cw=window.innerWidth||360,ch=window.innerHeight||740;
 syncCanvasViewport(cw,ch);
 var dpr=cv.width/cw;
 ctx2d.clearRect(0,0,cv.width,cv.height);
 ctx2d.save();ctx2d.scale(dpr,dpr);

 // Render Liquid Glass silhouette veils
 var vw=0;
 for(var v=0;v<vCount;v++){
  var vl=veils[v];
  var vdt=now-vl.t0;
  if(vdt<0){veils[vw++]=vl;continue;}
  var vu=vdt/vl.dur;
  if(vu>=1)continue;
  var vease=1-Math.pow(1-vu,3);
  var grow=vease*5;
  var lift=vease*4;
  var x=vl.x-grow,y=vl.y-grow-lift,w=vl.w+grow*2,h=vl.h+grow*2;
  var fade=Math.sin(Math.min(1,vu*2.4)*Math.PI*0.5)*Math.pow(1-vu,1.45);
  if(fade>0.01){
   drawRoundedRectPath(ctx2d,x,y,w,h,vl.r+grow*0.6);
   ctx2d.fillStyle='rgba(154,212,255,'+(0.20*fade).toFixed(3)+')';
   ctx2d.fill();
   ctx2d.lineWidth=1.25;
   ctx2d.strokeStyle='rgba(255,255,255,'+(0.58*fade).toFixed(3)+')';
   ctx2d.stroke();
  }
  veils[vw++]=vl;
 }
 vCount=vw;

 // Render fine glass mist motes
 var write=0;
 for(var i=0;i<pCount;i++){
  var p=particles[i];
  var dt=now-p.t0;
  if(dt<0){particles[write++]=p;continue;}
  var u=dt/p.dur;
  if(u>=1)continue;
  var ease=1-Math.pow(1-u,2.6);
  var x=p.x+p.vx*ease;
  var y=p.y+p.vy*ease;
  var fadeIn=u<0.14?(u/0.14):1;
  var fadeOut=Math.pow(1-u,1.65);
  var alpha=fadeIn*fadeOut;
  if(alpha<=0.01)continue;
  var rad=p.sz*(1-u*0.38);
  if(p.halo){
   ctx2d.globalAlpha=alpha*0.24;
   ctx2d.fillStyle='#A8D8FF';
   ctx2d.beginPath();
   ctx2d.arc(x,y,rad*2.5,0,6.283);
   ctx2d.fill();
  }
  ctx2d.globalAlpha=alpha*0.92;
  ctx2d.fillStyle=p.col;
  ctx2d.beginPath();
  ctx2d.arc(x,y,rad,0,6.283);
  ctx2d.fill();
  particles[write++]=p;
 }
 ctx2d.restore();
 pCount=write;
 if(pCount>0||vCount>0){
  requestAnimationFrame(stepParticles);
 }else{
  animRunning=false;
  particles.length=0;veils.length=0;
  cv.width=0;cv.height=0;ctx2d=null;
  if(pendingStop)finishCleanup();
 }
}

function animateElementOut(el,durMs){
 if(!el||!el.style)return null;
 var prevDisplay='';
 try{
  if(getComputedStyle(el).display==='inline'){
   prevDisplay=el.style.display||'';
   el.style.display='inline-block';
  }
 }catch(e){}
 if(reducedMotion){
  try{
   if(typeof el.animate==='function'){
    return {anim:el.animate([{opacity:1},{opacity:0}],{duration:160,easing:'ease-out',fill:'forwards'}),prevDisplay:prevDisplay};
   }
  }catch(e){}
  el.style.setProperty('opacity','0','important');
  return {anim:null,prevDisplay:prevDisplay};
 }
 try{
  if(typeof el.animate==='function'){
   var anim=el.animate([
    {opacity:1,transform:'scale(1) translateY(0px)',filter:'blur(0px) brightness(1)'},
    {opacity:0.76,transform:'scale(0.97) translateY(-2px)',filter:'blur(2px) brightness(1.14)',offset:0.35},
    {opacity:0,transform:'scale(0.91) translateY(-8px)',filter:'blur(8px) brightness(1.22)'}
   ],{duration:durMs,easing:'cubic-bezier(0.22,1,0.36,1)',fill:'forwards'});
   return {anim:anim,prevDisplay:prevDisplay};
  }
 }catch(e){}
 try{el.classList.add('ax-dc-snap');}catch(e2){}
 return {anim:null,prevDisplay:prevDisplay};
}

function detachResizeObs(){
 if(resizeObs){try{resizeObs.disconnect();}catch(e){}resizeObs=null;}
}
function watchSelected(el){
 detachResizeObs();
 if(!el||typeof ResizeObserver!=='function')return;
 try{
  resizeObs=new ResizeObserver(function(){
   if(selected===el&&selected.isConnected&&!rafSync){
    rafSync=requestAnimationFrame(function(){updateBox(false);});
   }
  });
  resizeObs.observe(el);
 }catch(e){}
}

function cancelBoxAnim(){
 if(animTimer){clearTimeout(animTimer);animTimer=0;}
 box.classList.remove('ax-dc-anim');
}
function hideBtn(){
 btnVisible=false;
 btn.style.setProperty('display','none','important');
 tagEl.style.setProperty('display','none','important');
}
function mountInLayer(useDoc){
 var targetParent=useDoc?docLayer:root;
 var posVal=useDoc?'absolute':'fixed';
 if(box.parentElement!==targetParent){
  cancelBoxAnim();
  targetParent.appendChild(box);
 }
 if(tagEl.parentElement!==targetParent){
  targetParent.appendChild(tagEl);
 }
 if(btn.parentElement!==targetParent){
  targetParent.appendChild(btn);
 }
 box.style.setProperty('position',posVal,'important');
 tagEl.style.setProperty('position',posVal,'important');
 btn.style.setProperty('position',posVal,'important');
}
function updateBox(animateMorph){
 rafSync=0;
 if(!selected||!selected.isConnected){
  cancelBoxAnim();
  box.style.opacity='0';hideBtn();return;
 }
 var r=selected.getBoundingClientRect();
 var vp=getViewport();
 if(r.width<2||r.height<2){
  box.style.opacity='0';hideBtn();return;
 }
 var useDoc=(trackMode==='doc');
 var targetParent=useDoc?docLayer:root;
 var sameLayer=(box.parentElement===targetParent)&&(box.style.opacity==='1');
 mountInLayer(useDoc);
 if(animateMorph&&sameLayer){
  if(animTimer)clearTimeout(animTimer);
  box.classList.add('ax-dc-anim');
  animTimer=setTimeout(function(){animTimer=0;box.classList.remove('ax-dc-anim');},190);
 }else{
  cancelBoxAnim();
 }
 var cs=getComputedStyle(selected);
 var br=cs.borderRadius||'8px';
 var o=targetParent.getBoundingClientRect();
 var ox=o.left,oy=o.top;
 var bx=r.left-ox,by=r.top-oy;
 box.style.transform='translate3d('+bx.toFixed(1)+'px,'+by.toFixed(1)+'px,0)';
 box.style.width=r.width.toFixed(1)+'px';
 box.style.height=r.height.toFixed(1)+'px';
 box.style.borderRadius=(br==='0px'?'10px':br);
 box.style.opacity='1';

 // Float the Hide pill directly over/above the selected element, clamped inside safe viewport bounds.
 var bottomSafe=Math.max(136,Number(window.__axDcBottomSafe||166));
 var minX=vp.l+64,maxX=Math.max(minX,vp.l+vp.w-64);
 var minY=vp.t+56,maxY=Math.max(minY+24,vp.t+vp.h-bottomSafe);
 var rawCx=Math.max(minX,Math.min(maxX,r.left+r.width*0.5));
 var rawCy=r.top+r.height*0.5;
 if(r.height<56){
  var aboveY=r.top-30,belowY=r.bottom+30;
  if(aboveY>=minY&&aboveY<=maxY)rawCy=aboveY;
  else if(belowY<=maxY&&belowY>=minY)rawCy=belowY;
  else rawCy=Math.max(minY,Math.min(maxY,aboveY));
 }else if(r.height>vp.h*0.48){
  var visTop=Math.max(r.top+34,minY);
  var visBot=Math.min(r.bottom-34,maxY);
  if(visBot>visTop)rawCy=(visTop+visBot)*0.5;
 }
 rawCy=Math.max(minY,Math.min(maxY,rawCy));
 var px=rawCx-ox,py=rawCy-oy;
 btnTx='translate3d('+px.toFixed(1)+'px,'+py.toFixed(1)+'px,0) translate(-50%,-50%)';
 btn.style.setProperty('transform',btnTx,'important');
 var offScreen=(r.bottom<vp.t-8||r.top>vp.t+vp.h+8||r.right<vp.l-8||r.left>vp.l+vp.w+8);
 if(offScreen){
  hideBtn();
 }else{
  btnVisible=true;
  btn.style.setProperty('display','inline-flex','important');
  btn.style.setProperty('visibility','visible','important');
  btn.style.setProperty('opacity','1','important');
  // Compact element label pill on the top-left edge of the selection box (auto-flips inside if near top)
  var lblText=friendlyLabel(selected);
  if(tagEl.textContent!==lblText)tagEl.textContent=lblText;
  var tagX=Math.max(vp.l+8,Math.min(vp.l+vp.w-140,r.left));
  var tagAbove=r.top-26;
  var tagY=(tagAbove>=vp.t+10)?tagAbove:Math.max(vp.t+10,r.top+6);
  // Avoid overlapping the Hide pill when the element is short
  if(Math.abs(tagY-rawCy)<30){
   tagEl.style.setProperty('display','none','important');
  }else{
   tagEl.style.setProperty('transform','translate3d('+(tagX-ox).toFixed(1)+'px,'+(tagY-oy).toFixed(1)+'px,0)','important');
   tagEl.style.setProperty('display','inline-flex','important');
   tagEl.style.setProperty('visibility','visible','important');
   tagEl.style.setProperty('opacity','1','important');
  }
 }
}
function onScrollSync(){
 if(!selected||!selected.isConnected)return;
 cancelBoxAnim();
 if(trackMode==='track'){
  updateBox(false);
  return;
 }
 if(!rafSync)rafSync=requestAnimationFrame(function(){updateBox(false);});
}
function onResizeSync(){
 if(!selected||!selected.isConnected)return;
 if(!rafSync)rafSync=requestAnimationFrame(function(){updateBox(false);});
}

function notifySel(){
 if(!selected){
  if(API&&API.onClearSelection)try{API.onClearSelection();}catch(e){}
  return;
 }
 var canUp=!!findNextParent(selected);
 var canDn=(childStack.length>0)||!!findBestChild(selected);
 if(API&&API.onSelect)try{API.onSelect(canUp,canDn);}catch(e){}
}

function selectEl(el,resetStack){
 if(!el){
  detachResizeObs();
  selected=null;childStack=[];trackMode='doc';syncTopLayer(false);updateBox(false);notifySel();return;
 }
 if(resetStack)childStack=[];
 selected=el;
 trackMode=detectTrackMode(el);
 syncTopLayer(isTopLayerTarget(el));
 watchSelected(el);
 updateBox(true);
 notifySel();
 if(API&&API.haptic)try{API.haptic(1);}catch(e){}
}

function hideSelected(){
 if(!selected||!selected.isConnected)return;
 var target=selected;
 if(isWholePage(target)){selectEl(null,true);return;}
 var paired=findPairedBackdrop(target);
 var hideTarget=(paired&&paired.contains(target)&&!isWholePage(paired)&&!hasAppChromeInside(paired))?paired:target;
 var extraBackdrop=(paired&&!paired.contains(target)&&looksLikeScrim(paired))?paired:null;
 var sel=genSelector(hideTarget);
 if(!sel||!verifySafeSelector(sel,hideTarget)){
  sel=strictStructuralSel(hideTarget,document);
 }
 if(!sel||!verifySafeSelector(sel,hideTarget)){
  selectEl(null,true);return;
 }
 var lbl=friendlyLabel(target);
 var modal=isModalLike(hideTarget)||!!extraBackdrop;
 var rect=hideTarget.getBoundingClientRect();
 var finalSel=sel;
 if(extraBackdrop){
  var bSel=genSelector(extraBackdrop);
  if(bSel&&bSel!==sel&&verifySafeSelector(bSel,extraBackdrop)){
   finalSel=sel+', '+bSel;
  }
 }
 detachResizeObs();
 selected=null;childStack=[];
 box.style.opacity='0';hideBtn();
 notifySel();
 if(API&&API.haptic){
  try{API.haptic(2);}catch(e){}
 }
 var exitDur=reducedMotion?220:340;
 spawnGlassDissolve(rect,hideTarget);
 var mainAnim=animateElementOut(hideTarget,exitDur);
 var bgAnim=extraBackdrop?animateElementOut(extraBackdrop,exitDur):null;
 setTimeout(function(){
  try{
   if(hideTarget.tagName==='DIALOG'&&typeof hideTarget.close==='function'&&hideTarget.open)hideTarget.close();
   if(hideTarget.hasAttribute&&hideTarget.hasAttribute('popover')&&typeof hideTarget.hidePopover==='function')hideTarget.hidePopover();
  }catch(ed){}
  var lParts=[],sRules=[];
  finalSel.split(',').forEach(function(p){
   var t=p.trim();
   if(!t)return;
   if(t.indexOf('>>>')>=0)sRules.push('/*AX_SHADOW:'+t+'*/');
   else lParts.push(t);
  });
  var localRule='';
  if(lParts.length){
   localRule+=lParts.join(', ')+'{display:none!important;visibility:hidden!important;opacity:0!important;pointer-events:none!important;}';
   if(modal){
    lParts.forEach(function(lp){
     if(/dialog|popover/i.test(lp)){
      localRule+='\n'+lp+'::backdrop{display:none!important;opacity:0!important;pointer-events:none!important;}';
     }
    });
   }
  }
  if(sRules.length)localRule+=(localRule?'\n':'')+sRules.join('\n');
  if(modal){
   localRule+='\nhtml,body{overflow-y:auto!important;}';
   try{
    [document.documentElement,document.body].forEach(function(n){
     if(!n||!n.style)return;
     var cs0=getComputedStyle(n);
     if(cs0.overflow==='hidden'||cs0.overflowY==='hidden'||cs0.overflow==='clip'){n.style.setProperty('overflow-y','auto','important');}
     if(cs0.position==='fixed'){n.style.setProperty('position','static','important');}
     if(cs0.touchAction==='none'){n.style.setProperty('touch-action','auto','important');}
    });
    var kids=document.body?document.body.children:[];
    for(var bi=0;bi<kids.length&&bi<40;bi++){
     var bk=kids[bi];
     if(!bk||bk===hideTarget||bk===extraBackdrop||isOwnUi(bk))continue;
     if(bk.hasAttribute&&bk.hasAttribute('inert'))bk.removeAttribute('inert');
     if(bk.getAttribute&&bk.getAttribute('aria-hidden')==='true')bk.removeAttribute('aria-hidden');
    }
   }catch(el){}
  }
  try{if(window.__axHideAppend)window.__axHideAppend(localRule);}catch(e0){}
  try{
   if(mainAnim&&mainAnim.anim)mainAnim.anim.cancel();
   if(mainAnim&&mainAnim.prevDisplay!==undefined&&hideTarget.style.display==='inline-block')hideTarget.style.display=mainAnim.prevDisplay;
   hideTarget.classList.remove('ax-dc-snap');
   if(bgAnim&&bgAnim.anim)bgAnim.anim.cancel();
   if(extraBackdrop)extraBackdrop.classList.remove('ax-dc-snap');
  }catch(e1){}
  if(API&&API.onHide)try{API.onHide(finalSel,lbl,modal);}catch(e2){}
 },exitDur-10);
}

function setBtnPressed(on){
 if(on){
  btn.classList.add('ax-dc-press');
  if(btnTx)btn.style.setProperty('transform',btnTx+' scale(0.93)','important');
 }else{
  btn.classList.remove('ax-dc-press');
  if(btnTx)btn.style.setProperty('transform',btnTx,'important');
 }
}
btn.addEventListener('pointerdown',function(e){e.stopPropagation();e.preventDefault();setBtnPressed(true);},true);
btn.addEventListener('touchstart',function(e){e.stopPropagation();setBtnPressed(true);},true);
btn.addEventListener('touchcancel',function(){setBtnPressed(false);},true);
btn.addEventListener('touchend',function(e){e.stopPropagation();e.preventDefault();setBtnPressed(false);suppressUntil=Date.now()+420;hideSelected();},true);
btn.addEventListener('click',function(e){e.stopPropagation();e.preventDefault();setBtnPressed(false);if(Date.now()<suppressUntil)return;hideSelected();},true);

function isBtnUi(node){
 if(!node||node.nodeType!==1)return false;
 return node===btn||!!(node.closest&&node.closest('#ax-dc-btn'));
}
function onTouchStart(e){
 if(isBtnUi(e.target))return;
 if(!e.touches||e.touches.length!==1){touchMoved=true;return;}
 touchStartX=e.touches[0].clientX;
 touchStartY=e.touches[0].clientY;
 touchMoved=false;
 e.stopPropagation();
}
function onTouchMove(e){
 if(isBtnUi(e.target))return;
 if(!e.touches||e.touches.length!==1){touchMoved=true;return;}
 if(Math.abs(e.touches[0].clientX-touchStartX)>10||Math.abs(e.touches[0].clientY-touchStartY)>10){
  touchMoved=true;
  cancelBoxAnim();
 }
}
function onTouchEnd(e){
 if(isBtnUi(e.target))return;
 if(touchMoved)return;
 e.preventDefault();e.stopPropagation();e.stopImmediatePropagation();
 suppressUntil=Date.now()+460;
 var t=e.changedTouches&&e.changedTouches[0];
 if(!t)return;
 pickAt(t.clientX,t.clientY);
}
function onClickBlock(e){
 if(isBtnUi(e.target))return;
 e.preventDefault();e.stopPropagation();e.stopImmediatePropagation();
 if(Date.now()<suppressUntil)return;
 pickAt(e.clientX,e.clientY);
}
function onStopOnly(e){
 if(isBtnUi(e.target))return;
 e.stopPropagation();e.stopImmediatePropagation();
}
function onPassiveBlock(e){
 if(isBtnUi(e.target))return;
 e.preventDefault();e.stopPropagation();e.stopImmediatePropagation();
}

function hitIframeAt(x,y,hitEl){
 try{
  var frames=document.querySelectorAll('iframe');
  var best=null,bestArea=Infinity;
  for(var i=0;i<frames.length&&i<60;i++){
   var f=frames[i];
   var r=f.getBoundingClientRect();
   if(r.width<24||r.height<24)continue;
   if(x>=r.left&&x<=r.right&&y>=r.top&&y<=r.bottom){
    var cs=getComputedStyle(f);
    if(cs.display==='none'||cs.visibility==='hidden'||parseFloat(cs.opacity)===0)continue;
    if(!hitEl||hitEl.contains(f)||hitEl===document.body||hitEl===document.documentElement){
     var a=r.width*r.height;
     if(a<bestArea){bestArea=a;best=f;}
    }
   }
  }
  return best;
 }catch(e){return null;}
}

function isTransparentWholePage(c){
 try{
  if(!isWholePage(c))return false;
  var bg=getComputedStyle(c).backgroundColor;
  return !bg||bg==='transparent'||bg==='rgba(0, 0, 0, 0)';
 }catch(e){return false;}
}
function collectHits(rootNode,x,y,depth,out){
 var list=rootNode.elementsFromPoint?rootNode.elementsFromPoint(x,y):(rootNode.elementFromPoint?[rootNode.elementFromPoint(x,y)]:[]);
 for(var i=0;i<list.length&&out.length<24;i++){
  var c=list[i];
  if(!c||isOwnUi(c)||isDecorativeNode(c))continue;
  try{
   var cs=getComputedStyle(c);
   if(cs.display==='none'||cs.visibility==='hidden'||(parseFloat(cs.opacity)===0&&c.tagName!=='IFRAME'))continue;
  }catch(e){}
  if(c.shadowRoot&&depth<5){
   collectHits(c.shadowRoot,x,y,depth+1,out);
  }
  if(isTransparentWholePage(c))continue;
  if(out.indexOf(c)<0)out.push(c);
 }
 return out;
}
function pickAt(x,y){
 lastTapX=x;lastTapY=y;
 var hits=[],hitFrame=null;
 // Drop shield pointer-events synchronously for <1ms so elementsFromPoint hits the real webpage underneath
 shield.style.setProperty('pointer-events','none','important');
 try{
  collectHits(document,x,y,0,hits);
  var rawTop=hits.length?hits[0]:null;
  hitFrame=hitIframeAt(x,y,rawTop);
 }finally{
  shield.style.setProperty('pointer-events','auto','important');
 }
 var cands=[];
 for(var i=0;i<hits.length&&cands.length<8;i++){
  var sc=snapCandidate(hits[i]);
  if(sc&&cands.indexOf(sc)<0)cands.push(sc);
 }
 var cand=hitFrame||(cands.length?cands[0]:null);
 // Smart priority: if topmost hit is a giant decorative backdrop/image/scrim, prefer a compact interactive control right at the tap point
 if(!hitFrame&&cand&&cands.length>1){
  var vw=window.innerWidth||360,vh=window.innerHeight||740,vpArea=vw*vh;
  var cr=cand.getBoundingClientRect();
  var ccs=getComputedStyle(cand);
  var hugeBg=(cr.width*cr.height>vpArea*0.20)&&(cand.tagName==='IMG'||ccs.pointerEvents==='none'||looksLikeScrim(cand)||!isInteractiveEl(cand));
  if(hugeBg){
   for(var j=1;j<cands.length;j++){
    var alt=cands[j];
    var ar=alt.getBoundingClientRect();
    if(isInteractiveEl(alt)&&ar.width*ar.height<vpArea*0.18&&ar.width>=20&&ar.height>=18){
     cand=alt;break;
    }
   }
  }
 }
 if(!cand){selectEl(null,true);return;}
 if(selected&&cand===selected){hideSelected();return;}
 selectEl(cand,true);
}

function finishCleanup(){
 pendingStop=false;
 cancelBoxAnim();
 if(rafSync){cancelAnimationFrame(rafSync);rafSync=0;}
 try{if(origWinOpen)window.open=origWinOpen;}catch(e){}
 if(pickerAdopted&&('adoptedStyleSheets' in document)){
  try{
   document.adoptedStyleSheets=Array.prototype.filter.call(document.adoptedStyleSheets,function(x){return x!==pickerAdopted;});
  }catch(e){}
  pickerAdopted=null;
 }
 syncTopLayer(false);
 var sh=document.getElementById(SHIELD_ID);if(sh)sh.remove();
 var d=document.getElementById(DOC_ID);if(d)d.remove();
 var r=document.getElementById(ROOT_ID);if(r)r.remove();
 var s=document.getElementById(ST_ID);if(s)s.remove();
 selected=null;childStack=[];particles.length=0;pCount=0;veils.length=0;vCount=0;ctx2d=null;
 window.__axDc=null;
}

shield.addEventListener('touchstart',onTouchStart,{passive:true});
shield.addEventListener('touchmove',onTouchMove,{passive:true});
shield.addEventListener('touchend',onTouchEnd,{passive:false});
shield.addEventListener('pointerdown',onStopOnly,{passive:true});
shield.addEventListener('pointerup',onStopOnly,{passive:true});
shield.addEventListener('click',onClickBlock,true);
shield.addEventListener('mousedown',onPassiveBlock,true);
shield.addEventListener('mouseup',onPassiveBlock,true);
shield.addEventListener('contextmenu',onPassiveBlock,true);
window.addEventListener('touchstart',onTouchStart,{capture:true,passive:true});
window.addEventListener('touchmove',onTouchMove,{capture:true,passive:true});
window.addEventListener('touchend',onTouchEnd,{capture:true,passive:false});
window.addEventListener('pointerdown',onStopOnly,{capture:true,passive:true});
window.addEventListener('pointerup',onStopOnly,{capture:true,passive:true});
window.addEventListener('click',onClickBlock,true);
window.addEventListener('mousedown',onPassiveBlock,true);
window.addEventListener('mouseup',onPassiveBlock,true);
window.addEventListener('contextmenu',onPassiveBlock,true);
window.addEventListener('submit',onPassiveBlock,true);
window.addEventListener('scroll',onScrollSync,{capture:true,passive:true});
window.addEventListener('resize',onResizeSync,{passive:true});
if(window.visualViewport){
 window.visualViewport.addEventListener('resize',onResizeSync,{passive:true});
 window.visualViewport.addEventListener('scroll',onResizeSync,{passive:true});
}

window.__axDc={
 active:true,
 resync:function(){
  if(selected&&selected.isConnected){
   if(!rafSync)rafSync=requestAnimationFrame(function(){updateBox(false);});
  }
 },
 expand:function(){
  if(!selected)return;
  var nxt=findNextParent(selected);
  if(!nxt)return;
  childStack.push(selected);
  selectEl(nxt,false);
 },
 shrink:function(){
  if(!selected)return;
  if(childStack.length){
   var prev=childStack.pop();
   if(prev&&prev.isConnected){selectEl(prev,false);return;}
  }
  var kid=findBestChild(selected);
  if(kid&&kid.isConnected)selectEl(kid,false);
 },
 hideNow:hideSelected,
 stop:function(){
  if(!window.__axDc)return;
  window.__axDc.active=false;
  detachResizeObs();
  window.removeEventListener('touchstart',onTouchStart,true);
  window.removeEventListener('touchmove',onTouchMove,true);
  window.removeEventListener('touchend',onTouchEnd,true);
  window.removeEventListener('pointerdown',onStopOnly,true);
  window.removeEventListener('pointerup',onStopOnly,true);
  window.removeEventListener('click',onClickBlock,true);
  window.removeEventListener('mousedown',onPassiveBlock,true);
  window.removeEventListener('mouseup',onPassiveBlock,true);
  window.removeEventListener('contextmenu',onPassiveBlock,true);
  window.removeEventListener('submit',onPassiveBlock,true);
  try{if(origWinOpen)window.open=origWinOpen;}catch(e){}
  shield.style.setProperty('pointer-events','none','important');
  window.removeEventListener('scroll',onScrollSync,true);
  window.removeEventListener('resize',onResizeSync);
  if(window.visualViewport){
   window.visualViewport.removeEventListener('resize',onResizeSync);
   window.visualViewport.removeEventListener('scroll',onResizeSync);
  }
  box.style.opacity='0';hideBtn();
  if(animRunning&&(pCount>0||vCount>0)){
   pendingStop=true;
  }else{
   finishCleanup();
  }
 }
};
}catch(e){}})();""";
}
