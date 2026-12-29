import 'dark_engine.dart';
import 'privacy_engine.dart';
/// Pure-Dart WebView document-start & runtime JS generator matching Kotlin `BrowserState.kt`.
/// Keeps all page enhancement logic in Dart while the Android PlatformView acts as a thin executor.
class WebViewScripts {
  /// Removes 300ms double-tap delay, adds smart PTR inner-scroll/zoom/shorts/modal guard,
  /// and triggers speculative DNS prewarm on finger touchstart before navigation clicks land.
  static const String earlyTouchJs = r'''(function(){
try{
 var CSS='html,body,a,button,input,select,textarea,label,summary,[role=button],[onclick]{touch-action:manipulation}';
 var _tDone=false;
 if(typeof CSSStyleSheet==='function'&&'adoptedStyleSheets' in document){
  try{var _tSh=new CSSStyleSheet();_tSh.replaceSync(CSS);document.adoptedStyleSheets=document.adoptedStyleSheets.concat([_tSh]);_tDone=true;}catch(eT){}
 }
 if(!_tDone){
  function add(){
   if(!document.head)return false;
   if(document.getElementById('lq-touch'))return true;
   var st=document.createElement('style');st.id='lq-touch';st.textContent=CSS;
   document.head.appendChild(st);
   return true;
  }
  if(!add()){
   document.addEventListener('DOMContentLoaded',add,{once:true});
  }
 }
 if(window===window.top&&!window.__lqPtrGuard){
  window.__lqPtrGuard=1;
  var _lastHostPre='',_preConn={},_preConnCnt=0,_ptrDown=false,_ptrBlockedNow=false;
  function _setPtrBlk(blk){
   _ptrBlockedNow=!!blk;
   try{var b=window.AurexFlutterMedia;if(b&&b.setInnerScroll)b.setInnerScroll(_ptrBlockedNow);}catch(e){}
  }
  document.addEventListener('touchstart',function(ev){
   try{
    _ptrDown=true;
    var b=window.AurexFlutterMedia;
    if(!b)return;
    var a=ev.target&&ev.target.closest?ev.target.closest('a[href]'):null;
    if(a&&a.hostname&&a.hostname!==location.hostname&&a.hostname!==_lastHostPre){
     _lastHostPre=a.hostname;
     if(b.prewarmHost)b.prewarmHost(a.hostname);
     if(!_preConn[a.hostname]&&_preConnCnt<6&&(a.protocol==='https:'||a.protocol==='http:')){
      _preConn[a.hostname]=1;_preConnCnt++;
      try{
       var lk=document.createElement('link');lk.rel='preconnect';lk.href=a.protocol+'//'+a.hostname;
       (document.head||document.documentElement).appendChild(lk);
      }catch(ep){}
     }
    }
    var sy=window.scrollY||(document.scrollingElement?document.scrollingElement.scrollTop:0)||0;
    if(sy>2){_setPtrBlk(true);return;}
    var blk=false;
    var locP=(location.pathname||'').toLowerCase(),locH=(location.hostname||'').toLowerCase();
    if(locP.indexOf('/shorts')===0||locP.indexOf('/reel')===0||locP.indexOf('/stories')===0||locH.indexOf('tiktok.com')>=0||locH.indexOf('maps.google.')>=0)blk=true;
    if(!blk&&ev.touches&&ev.touches.length>1)blk=true;
    if(!blk&&window.visualViewport&&window.visualViewport.scale>1.04)blk=true;
    if(!blk){
     var de=document.documentElement,bd=document.body;
     if(de){var dcs=getComputedStyle(de);if(dcs&&(dcs.overscrollBehaviorY==='none'||dcs.overscrollBehaviorY==='contain'))blk=true;}
     if(!blk&&bd){var bcs=getComputedStyle(bd);if(bcs&&(bcs.overscrollBehaviorY==='none'||bcs.overscrollBehaviorY==='contain'))blk=true;}
    }
    if(!blk){
     var el=ev.target;
     if(el&&el.nodeType===3)el=el.parentElement;
     var steps=0;
     while(el&&el.nodeType===1&&steps<24){
      steps++;
      var tn=el.tagName;
      if(tn==='CANVAS'||tn==='TEXTAREA'||tn==='SELECT'||tn==='VIDEO'||el.isContentEditable||tn==='YTM-REEL-VIDEO-RENDERER'||tn==='YTD-REEL-VIDEO-RENDERER'){blk=true;break;}
      if(tn==='INPUT'&&(el.type==='range'||el.type==='color')){blk=true;break;}
      var role=el.getAttribute&&el.getAttribute('role');
      if(role==='slider'||role==='dialog'||el.getAttribute('aria-modal')==='true'||el.getAttribute('draggable')==='true'){blk=true;break;}
      if(el.scrollTop>1&&el.scrollHeight>el.clientHeight+4){blk=true;break;}
      var ecs=getComputedStyle(el);
      if(ecs){
       var ob=ecs.overscrollBehaviorY;
       if(ob==='contain'||ob==='none'){blk=true;break;}
       var ta=ecs.touchAction;
       if(ta==='none'||ta==='pan-x'){blk=true;break;}
      }
      el=el.parentElement;
     }
    }
    _setPtrBlk(blk);
   }catch(e){}
  },{passive:true,capture:true});
  document.addEventListener('touchmove',function(ev){
   if(!_ptrDown||_ptrBlockedNow)return;
   try{
    if(ev.defaultPrevented){_setPtrBlk(true);return;}
    var sy=window.scrollY||(document.scrollingElement?document.scrollingElement.scrollTop:0)||0;
    if(sy>1){_setPtrBlk(true);return;}
   }catch(e){}
  },{passive:true,capture:false});
  document.addEventListener('scroll',function(){
   if(_ptrDown&&!_ptrBlockedNow)_setPtrBlk(true);
  },{passive:true,capture:true});
  var _endPtr=function(){_ptrDown=false;};
  document.addEventListener('touchend',_endPtr,{passive:true,capture:true});
  document.addEventListener('touchcancel',_endPtr,{passive:true,capture:true});
 }
}catch(e){}
})();''';

  /// Desktop Mode viewport & screen adapter (`width=1280, user-scalable=yes` + desktop screen dimensions).
  static const String desktopViewportJs = r'''(function(){try{
if(window!==window.top)return;
var TARGET='width=1280, user-scalable=yes';
function applyVp(){
 try{
  var h=document.head||document.documentElement;if(!h)return;
  var ms=document.querySelectorAll('meta[name="viewport" i]');
  if(ms.length===0){
   var m=document.createElement('meta');m.name='viewport';m.content=TARGET;h.appendChild(m);
  }else{
   for(var i=0;i<ms.length;i++){if(ms[i].getAttribute('content')!==TARGET)ms[i].setAttribute('content',TARGET);}
  }
 }catch(e){}
}
try{
 var sw=Math.max(1280,screen.width||1280),sh=Math.max(800,screen.height||800);
 Object.defineProperty(screen,'width',{get:function(){return sw;},configurable:true});
 Object.defineProperty(screen,'availWidth',{get:function(){return sw;},configurable:true});
 Object.defineProperty(screen,'height',{get:function(){return sh;},configurable:true});
 Object.defineProperty(screen,'availHeight',{get:function(){return sh;},configurable:true});
}catch(e){}
applyVp();
if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',applyVp,{once:true});}
try{
 var vpMo=new MutationObserver(function(muts){
  for(var i=0;i<muts.length;i++){
   var m=muts[i];
   if(m.type==='attributes'&&m.target&&m.target.tagName==='META'&&/^viewport$/i.test(m.target.name||'')){applyVp();return;}
   var a=m.addedNodes;
   for(var j=0;a&&j<a.length;j++){
    if(a[j].nodeType===1&&(a[j].tagName==='META'||a[j].tagName==='HEAD')){
     applyVp();
     if(a[j].tagName==='HEAD'&&document.head){try{vpMo.disconnect();vpMo.observe(document.head,{childList:true,subtree:false,attributes:true,attributeFilter:['content']});}catch(e){}}
     return;
    }
   }
  }
 });
 if(document.head){vpMo.observe(document.head,{childList:true,subtree:false,attributes:true,attributeFilter:['content']});}
 else if(document.documentElement){vpMo.observe(document.documentElement,{childList:true,subtree:false});}
}catch(e){}
}catch(e){}})();''';

  /// Instant phone-width viewport snap executed right before reloading into Mobile mode.
  static const String mobileResetJs = r'''(function(){try{
var ms=document.querySelectorAll('meta[name="viewport" i]');
var t='width=device-width, initial-scale=1.0';
if(ms.length===0){
 var h=document.head||document.documentElement;
 if(h){var m=document.createElement('meta');m.name='viewport';m.content=t;h.appendChild(m);}
}else{
 for(var i=0;i<ms.length;i++)ms[i].setAttribute('content',t);
}
}catch(e){}})();''';

  /// Floating Bottom Toolbar scroll-clearance inset (automatically zero in fullscreen).
  static const String floatingBarInsetJs = r'''(function(){try{
if(window!==window.top)return;
function apply(){
 var h=document.head||document.documentElement;if(!h)return;
 var st=document.getElementById('__axFloatPad');
 if(!st){st=document.createElement('style');st.id='__axFloatPad';h.appendChild(st);}
 st.textContent='html{scroll-padding-bottom:84px!important;}body::after{content:"";display:block;height:76px;pointer-events:none;background:transparent;}@media(display-mode:fullscreen){body::after{height:0!important;}}:fullscreen body::after{height:0!important;}';
}
if(document.head||document.documentElement)apply();
else document.addEventListener('DOMContentLoaded',apply,{once:true});
}catch(e){}})();''';

  /// Lightweight Slow-Network DOM optimizer (lazy offscreen iframes, async img decode, no speculative prefetch).
  static const String slowNetJs = r'''(function(){try{
if(window.__axSlowNet)return;window.__axSlowNet=1;
function slim(root){
 try{
  if(!root||!root.querySelectorAll)return;
  var vh=window.innerHeight||800;
  var imgs=root.querySelectorAll('img:not([decoding])');
  for(var i=0;i<imgs.length&&i<140;i++){try{imgs[i].setAttribute('decoding','async');}catch(e){}}
  var frs=root.querySelectorAll('iframe:not([loading])');
  for(var j=0;j<frs.length&&j<24;j++){
   try{
    var fr=frs[j],rf=fr.getBoundingClientRect();
    var fsrc=String(fr.getAttribute('src')||'').toLowerCase();
    var isVidFrame=fr.hasAttribute('allowfullscreen')||/(?:embed|player|video|stream|watch|play|hls|vid)/.test(fsrc);
    if(!isVidFrame&&rf.top>vh*1.05)fr.setAttribute('loading','lazy');
   }catch(e){}
  }
  var meds=root.querySelectorAll('video:not([autoplay]),audio:not([autoplay])');
  for(var k=0;k<meds.length&&k<24;k++){
   try{
    var me=meds[k],mr=me.getBoundingClientRect();
    var isMainPlayer=me.tagName==='VIDEO'&&(mr.width>=200||mr.height>=120||me.hasAttribute('controls'));
    if(!isMainPlayer&&me.paused&&me.getAttribute('preload')!=='none')me.setAttribute('preload','none');
   }catch(e){}
  }
  var pfs=root.querySelectorAll('link[rel="prefetch"],link[rel="prerender"]');
  for(var m=0;m<pfs.length;m++){try{pfs[m].remove();}catch(e){}}
 }catch(e){}
}
function startSlim(){
 slim(document);
 try{
  var tm=0;
  var mo=new MutationObserver(function(){
   if(tm)return;
   tm=setTimeout(function(){tm=0;slim(document);},220);
  });
  if(document.documentElement){
   mo.observe(document.documentElement,{childList:true,subtree:true});
   setTimeout(function(){try{mo.disconnect();}catch(e){}},3500);
  }
 }catch(e){}
}
if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',startSlim,{once:true});
else startSlim();
}catch(e){}})();''';

  /// Hardware H.264 codec lock on YouTube for low-end/software-VP9 devices.
  static const String earlyH264Js = r'''(function(){
try{
 var h=location.hostname||'';
 if(h.indexOf('youtube')<0&&h.indexOf('youtu.be')<0)return;
 var bad=/vp0?9|av01/i;
 var ms=window.MediaSource;
 if(ms&&ms.isTypeSupported){
  var o=ms.isTypeSupported.bind(ms);
  ms.isTypeSupported=function(t){try{if(t&&bad.test(String(t)))return false;}catch(e){}return o(t);};
 }
 var cp=HTMLMediaElement.prototype.canPlayType;
 HTMLMediaElement.prototype.canPlayType=function(t){try{if(t&&bad.test(String(t)))return '';}catch(e){}return cp.call(this,t);};
 var mc=navigator.mediaCapabilities;
 if(mc&&mc.decodingInfo){
  var od=mc.decodingInfo.bind(mc);
  mc.decodingInfo=function(c){
   try{var ct=c&&c.video&&c.video.contentType;
    if(ct&&bad.test(String(ct)))return Promise.resolve({supported:false,smooth:false,powerEfficient:false});}catch(e){}
   return od(c);
  };
 }
}catch(e){}
})();''';

  /// YouTube UX Enhancer: disables muted feed preview players & unmutes real Watch/Shorts/Live videos.
  static const String ytUxJs = r'''(function(){
try{
 var h=(location.hostname||'').toLowerCase();
 if(!/(^|\.)youtube(-nocookie)?\.com$/.test(h)&&h!=='youtu.be')return;
 if(window.__axYtUx)return;window.__axYtUx=1;
 var isYtMusic=h==='music.youtube.com';
 function navKey(){return (location.pathname||'')+(location.search||'');}
 function isWatchUrl(){
  if(isYtMusic)return true;
  var p=(location.pathname||'').toLowerCase();
  return p.indexOf('/watch')===0||p.indexOf('/shorts')===0||p.indexOf('/live')===0||p.indexOf('/embed')===0;
 }
 function isPreviewEl(v){
  try{
   if(!v||isYtMusic)return false;
   if(v.closest&&v.closest('ytm-video-preview-renderer,ytd-video-preview,#inline-preview-player,.ytm-inline-preview-player,ytm-media-item-thumbnail-overlay-inline-preview'))return true;
   if(!isWatchUrl()){
    var mp=document.getElementById('movie_player')||document.getElementById('shorts-player');
    if(!mp||!mp.contains||!mp.contains(v))return true;
    if(mp.closest&&mp.closest('ytm-video-preview-renderer,ytd-video-preview,#inline-preview-player'))return true;
   }
  }catch(e){}
  return false;
 }
 function injectPreviewOffCss(){
  try{
   if(isYtMusic||document.getElementById('__axYtNoPrev'))return;
   var st=document.createElement('style');
   st.id='__axYtNoPrev';
   st.textContent='ytm-video-preview-renderer,ytd-video-preview,#inline-preview-player,.ytm-inline-preview-player,ytm-media-item-thumbnail-overlay-inline-preview,ytd-moving-thumbnail-renderer{display:none!important;visibility:hidden!important;pointer-events:none!important;opacity:0!important}';
   (document.head||document.documentElement).appendChild(st);
  }catch(e){}
 }
 injectPreviewOffCss();
 document.addEventListener('DOMContentLoaded',injectPreviewOffCss,{once:true});
 try{
  var oPlay=HTMLMediaElement.prototype.play;
  if(typeof oPlay==='function'&&!oPlay.__axYtPrev){
   var wPlay=function(){
    if(this&&this.tagName==='VIDEO'&&isPreviewEl(this)){
     try{this.pause();this.muted=true;this.removeAttribute('src');}catch(e){}
     return Promise.resolve();
    }
    return oPlay.apply(this,arguments);
   };
   wPlay.__axYtPrev=1;
   HTMLMediaElement.prototype.play=wPlay;
  }
 }catch(e){}
 var lastKey=navKey(),navAt=Date.now(),userMutedKey='';
 function syncNav(){
  var k=navKey();
  if(k!==lastKey){lastKey=k;navAt=Date.now();userMutedKey='';window.__axYtUserMutedKey='';}
 }
 function isAdNow(){
  try{
   var mp=document.getElementById('movie_player')||document.querySelector('.html5-video-player');
   return !!(mp&&mp.classList&&(mp.classList.contains('ad-showing')||mp.classList.contains('ad-interrupting')));
  }catch(e){return false;}
 }
 function userMuted(){
  syncNav();
  var k=lastKey;
  return (userMutedKey&&userMutedKey===k)||(window.__axYtUserMutedKey&&window.__axYtUserMutedKey===k);
 }
 document.addEventListener('click',function(e){
  try{
   if(!e||!e.isTrusted)return;
   var el=e.target&&e.target.closest?e.target.closest('button,[role="button"]'):null;
   if(!el)return;
   var al=String(el.getAttribute('aria-label')||el.getAttribute('title')||'').toLowerCase();
   var cls=String(el.className||'').toLowerCase();
   if(al.indexOf('unmute')>=0||cls.indexOf('unmute')>=0){
    userMutedKey='';window.__axYtUserMutedKey='';
   }else if(al.indexOf('mute')>=0||cls.indexOf('mute-button')>=0){
    var v=document.querySelector('#movie_player video,video.html5-main-video,video');
    var willMute=v?!v.muted:true;
    var k=navKey();
    userMutedKey=willMute?k:'';
    window.__axYtUserMutedKey=userMutedKey;
   }
  }catch(ex){}
 },true);
 function ensureUnmuted(v){
  try{
   syncNav();
   if(!isWatchUrl()||isAdNow()||userMuted())return;
   if(v&&isPreviewEl(v)){try{v.pause();}catch(ep){}return;}
   var mp=document.getElementById('movie_player')||document.getElementById('shorts-player')||document.querySelector('.html5-video-player');
   var target=v||(mp&&mp.querySelector&&mp.querySelector('video'))||document.querySelector('video.html5-main-video,video');
   if(!target||isPreviewEl(target))return;
   if(target.muted||target.volume<0.05){
    try{target.muted=false;}catch(e1){}
    try{if(target.volume<0.05)target.volume=1;}catch(e2){}
    try{if(mp&&typeof mp.unMute==='function')mp.unMute();}catch(e3){}
    try{if(mp&&typeof mp.getVolume==='function'&&mp.getVolume()<5&&typeof mp.setVolume==='function')mp.setVolume(100);}catch(e4){}
   }
  }catch(e){}
 }
 ['loadedmetadata','canplay','play','playing'].forEach(function(ev){
  document.addEventListener(ev,function(e){
   var t=e&&e.target;
   if(!t||t.tagName!=='VIDEO')return;
   if(isPreviewEl(t)){try{t.pause();t.muted=true;}catch(ep){}return;}
   ensureUnmuted(t);
   setTimeout(function(){ensureUnmuted(t);},120);
  },true);
 });
 ['yt-navigate-finish','yt-page-data-updated','popstate'].forEach(function(ev){
  document.addEventListener(ev,function(){
   syncNav();
   if(isWatchUrl()){setTimeout(function(){ensureUnmuted(null);},160);}
  },{passive:true});
 });
}catch(e){}
})();''';

  /// YouTube background playback visibility shield (only active while `window.__axBgPlay !== false`).
  static const String ytBackgroundVisibilityJs = r'''(function(){
try{
 var h=(location.hostname||'').toLowerCase();
 if(!/(^|\.)youtube(-nocookie)?\.com$/.test(h)&&h!=='youtu.be')return;
 if(window.__aurexVis)return;window.__aurexVis=1;
 var origH=Object.getOwnPropertyDescriptor(Document.prototype,'hidden');
 var origWH=Object.getOwnPropertyDescriptor(Document.prototype,'webkitHidden');
 var origVS=Object.getOwnPropertyDescriptor(Document.prototype,'visibilityState');
 var origWVS=Object.getOwnPropertyDescriptor(Document.prototype,'webkitVisibilityState');
 try{
  Object.defineProperty(Document.prototype,'hidden',{get:function(){return window.__axBgPlay===false?(origH&&origH.get?origH.get.call(this):false):false;},configurable:true,enumerable:true});
  Object.defineProperty(Document.prototype,'webkitHidden',{get:function(){return window.__axBgPlay===false?(origWH&&origWH.get?origWH.get.call(this):false):false;},configurable:true,enumerable:true});
  Object.defineProperty(Document.prototype,'visibilityState',{get:function(){return window.__axBgPlay===false?(origVS&&origVS.get?origVS.get.call(this):'visible'):'visible';},configurable:true,enumerable:true});
  Object.defineProperty(Document.prototype,'webkitVisibilityState',{get:function(){return window.__axBgPlay===false?(origWVS&&origWVS.get?origWVS.get.call(this):'visible'):'visible';},configurable:true,enumerable:true});
 }catch(e){}
 var BLOCKED=['visibilitychange','webkitvisibilitychange','mozvisibilitychange','blur','pagehide'];
 function wrapAdd(proto){
  var orig=proto.addEventListener;
  if(!orig||orig.__aurexWrapped)return;
  var w=function(type,fn,opts){
   if(window.__axBgPlay!==false&&BLOCKED.indexOf(type)>=0)return;
   return orig.call(this,type,fn,opts);
  };
  w.__aurexWrapped=true;
  proto.addEventListener=w;
 }
 try{wrapAdd(Document.prototype);}catch(e){}
 try{wrapAdd(Window.prototype);}catch(e){}
 setInterval(function(){try{if(window.__axBgPlay!==false)window._lact=Date.now();}catch(e){}},15000);
}catch(e){}
})();''';

  static String buildDynamicBootScript({
    required bool desktopMode,
    required bool floatingBottomInset,
    required bool slowNet,
    required bool backgroundPlay,
    bool h264Lock = false,
    bool gpcEnabled = true,
    bool fingerprintShield = true,
    bool includeDarkEngine = true,
  }) {
    final sb = StringBuffer()
      ..writeln('window.__axBgPlay=${backgroundPlay ? "true" : "false"};');
    if (includeDarkEngine) sb.writeln(DarkEngine.js);
    if (gpcEnabled) sb.writeln(PrivacyScripts.gpcJs);
    if (fingerprintShield) {
      sb.writeln(PrivacyScripts.fingerprintShieldJs);
      sb.writeln(PrivacyScripts.webrtcShieldJs);
    }
    sb.writeln(earlyTouchJs);
    if (desktopMode) sb.writeln(desktopViewportJs);
    if (floatingBottomInset) sb.writeln(floatingBarInsetJs);
    if (slowNet) sb.writeln(slowNetJs);
    if (h264Lock) sb.writeln(earlyH264Js);
    sb.writeln("if(window===window.top&&/(^|\\.)youtu(\\.be|be(-nocookie)?\\.com)\$/i.test(location.hostname||'')){");
    sb.writeln(ytUxJs);
    if (backgroundPlay) sb.writeln(ytBackgroundVisibilityJs);
    sb.writeln('}');
    return sb.toString();
  }
}
