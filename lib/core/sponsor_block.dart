import 'dart:async';
import 'dart:convert';
import 'aurex_prefs.dart';
import 'engines/aurex_http.dart';
import 'rust_core_ffi.dart';

enum SbAction {
  skip('skip', 'Auto-skip'),
  manual('manual', 'Manual skip'),
  show('show', 'Show in seekbar'),
  off('off', 'Off');

  final String code;
  final String label;
  const SbAction(this.code, this.label);

  SbAction next() => switch (this) {
        SbAction.skip => SbAction.manual,
        SbAction.manual => SbAction.show,
        SbAction.show => SbAction.off,
        SbAction.off => SbAction.skip,
      };

  static SbAction fromCode(String? raw) => switch ((raw ?? '').trim().toLowerCase()) {
        'skip' => SbAction.skip,
        'manual' => SbAction.manual,
        'show' => SbAction.show,
        'off' => SbAction.off,
        _ => SbAction.off,
      };
}

class SbCategory {
  final String id;
  final String title;
  final String desc;
  final int colorValue;
  final SbAction defaultAction;
  const SbCategory(this.id, this.title, this.desc, this.colorValue, this.defaultAction);

  String get hexColor => '#${(colorValue & 0xFFFFFF).toRadixString(16).toUpperCase().padLeft(6, '0')}';

  // Official SponsorBlock category colors (with legible bright blue for outro on dark seekbars)
  static const List<SbCategory> all = [
    SbCategory('sponsor', 'Sponsor', 'Paid promotions & sponsorships', 0xFF00D400, SbAction.skip),
    SbCategory('selfpromo', 'Self-promotion', 'Merch, Patreon & unpaid plugs', 0xFFFFFF00, SbAction.skip),
    SbCategory('interaction', 'Interaction reminder', 'Like, subscribe & bell reminders', 0xFFCC00FF, SbAction.off),
    SbCategory('intro', 'Intermission / Intro', 'Intro animations & pauses', 0xFF00FFFF, SbAction.off),
    SbCategory('outro', 'Endcards / Credits', 'Endcards, credits & sign-offs', 0xFF2B6CFF, SbAction.off),
    SbCategory('preview', 'Preview / Recap', 'Quick recaps or hook previews', 0xFF008FD6, SbAction.off),
    SbCategory('filler', 'Filler tangent', 'Off-topic jokes & tangents', 0xFF7300FF, SbAction.off),
    SbCategory('music_offtopic', 'Non-music section', 'Non-music parts in music videos', 0xFFFF9900, SbAction.off),
  ];

  static SbCategory? byId(String id) {
    for (final c in all) {
      if (c.id == id) return c;
    }
    return null;
  }
}

class SbSegment {
  final String uuid;
  final String category;
  final double startSec;
  final double endSec;
  const SbSegment({required this.uuid, required this.category, required this.startSec, required this.endSec});
  double get duration => (endSec - startSec).clamp(0.0, 36000.0);
  int get colorValue => SbCategory.byId(category)?.colorValue ?? 0xFF00D400;
  String get hexColor => SbCategory.byId(category)?.hexColor ?? '#00D400';
  String get label => SbCategory.byId(category)?.title ?? 'Segment';
}

class SbSkipNotice {
  final String uuid;
  final String category;
  final String label;
  final double backToSec;
  final double skipToSec;
  final double durationSec;
  final bool manualPrompt;
  final int colorValue;
  const SbSkipNotice({
    this.uuid = '',
    this.category = 'sponsor',
    required this.label,
    required this.backToSec,
    required this.skipToSec,
    this.durationSec = 0.0,
    required this.manualPrompt,
    required this.colorValue,
  });
}

class SponsorBlockEngine {
  static const String defaultServer = 'https://sponsor.ajay.app';
  static final RegExp _wwwRe = RegExp(r'^www\.');
  static final RegExp _vidRe = RegExp(r'^[A-Za-z0-9_-]{11}$');

  static const String clearJs =
      "(function(){try{"
      "window.__axSbId='';window.__axSbSegs=[];window.__axSbDone={};window.__axSbJsActive=0;"
      "if(window.__axSbTimer){clearInterval(window.__axSbTimer);window.__axSbTimer=0;}"
      "if(window.__axSbMut){try{window.__axSbMut.disconnect();}catch(e){}window.__axSbMut=null;}"
      "var p=document.getElementById('__axSbPill');if(p&&p.parentNode)p.parentNode.removeChild(p);"
      "var ms=document.querySelectorAll('.__axSbLayer,.__axSbMark');for(var i=0;i<ms.length;i++){ms[i].parentNode&&ms[i].parentNode.removeChild(ms[i]);}"
      "}catch(e){}})();";

  static const String _injectTemplateJs = r'''(function(){try{
var vid=__SB_VID__,segs=__SB_SEGS__,opts=__SB_OPTS__,onlyIfMissing=__SB_OIM__;
if(onlyIfMissing&&window.__axSbHooked&&window.__axSbJsActive&&window.__axSbId===vid&&window.__axSbSegs&&window.__axSbSegs.length===segs.length){
 window.__axSbOpts=opts;
 if(window.__axSbEnsureMut)window.__axSbEnsureMut();
 if(!window.__axSbTimer&&(window.__axSbGuardedTick||window.__axSbTick))window.__axSbTimer=setInterval(window.__axSbGuardedTick||window.__axSbTick,350);
 if(window.__axSbRepaint)window.__axSbRepaint();
 return;
}
var sameVid=(window.__axSbId===vid);
window.__axSbId=vid;window.__axSbSegs=segs;window.__axSbOpts=opts;
if(!sameVid){window.__axSbDone={};window.__axSbUndo=null;window.__axSbManIdx=-1;}
else{window.__axSbDone=window.__axSbDone||{};}
window.__axSbBarSig='';window.__axSbJsActive=1;
if(!sameVid){var oldP=document.getElementById('__axSbPill');if(oldP&&oldP.parentNode)oldP.parentNode.removeChild(oldP);}
var oldM=document.querySelectorAll('.__axSbLayer,.__axSbMark');for(var j=0;j<oldM.length;j++){oldM[j].parentNode&&oldM[j].parentNode.removeChild(oldM[j]);}
if(window.__axSbHooked){
 if(window.__axSbEnsureMut)window.__axSbEnsureMut();
 if(!window.__axSbTimer&&(window.__axSbGuardedTick||window.__axSbTick))window.__axSbTimer=setInterval(window.__axSbGuardedTick||window.__axSbTick,350);
 if(window.__axSbRepaint)window.__axSbRepaint();
 if(window.__axSbTick)window.__axSbTick();
 return;
}
window.__axSbHooked=1;
function getVid(){
 try{
  var m=location.href.match(/(?:[?&]v=|\/shorts\/|\/live\/|\/embed\/|\/v\/|youtu\.be\/)([A-Za-z0-9_-]{11})/);
  if(m&&m[1])return m[1];
  var mp=document.getElementById('movie_player');
  if(mp&&typeof mp.getVideoData==='function'){var vd=mp.getVideoData();if(vd&&vd.video_id)return vd.video_id;}
  var ipr=window.ytInitialPlayerResponse;
  if(ipr&&ipr.videoDetails&&ipr.videoDetails.videoId)return ipr.videoDetails.videoId;
 }catch(e){}
 return '';
}
function fmtDur(sec){
 var s=Math.max(1,Math.round(sec||0));
 if(s<60)return s+'s';
 var m=Math.floor(s/60),r=s%60;
 return r===0?(m+'m'):(m+'m '+r+'s');
}
function isWhitelisted(){
 try{
  var o=window.__axSbOpts;if(!o||!o.wl||!o.wl.length)return false;
  var cands=[];
  var sels=['ytm-slim-owner-renderer a[href*="/@"]','ytd-channel-name a','a[href*="/@"]','ytm-slim-owner-renderer .slim-owner-channel-name','.ytm-slim-owner-channel-name'];
  for(var i=0;i<sels.length;i++){
   var el=document.querySelector(sels[i]);if(!el)continue;
   var txt=(el.textContent||'').trim().toLowerCase().replace(/^@/,'');
   if(txt)cands.push(txt);
   var href=(el.getAttribute('href')||'').toLowerCase();
   var hm=href.match(/\/@([^/?#]+)/);
   if(hm&&hm[1])cands.push(hm[1]);
  }
  for(var a=0;a<o.wl.length;a++){
   var w=o.wl[a];
   for(var b=0;b<cands.length;b++){
    if(cands[b]===w||cands[b].indexOf(w)>=0)return true;
   }
  }
 }catch(e){}
 return false;
}
function activeVideo(){
 var list=document.querySelectorAll('video.html5-main-video,video');
 if(!list.length)return null;
 var best=null;
 for(var i=0;i<list.length;i++){
  var v=list[i];
  if(!v||!isFinite(v.currentTime))continue;
  var r=v.getBoundingClientRect();
  var vis=r.width>20&&r.height>20&&r.bottom>0&&r.top<(window.innerHeight||900);
  if(!v.paused&&!v.ended&&vis)return v;
  if(!v.paused&&!v.ended&&!best)best=v;
 }
 if(best)return best;
 for(var j=0;j<list.length;j++){
  var v2=list[j],r2=v2.getBoundingClientRect();
  if(r2.width>20&&r2.height>20&&isFinite(v2.currentTime))return v2;
 }
 return list[0];
}
function seekTo(v,t){
 var mp=document.getElementById('movie_player');
 try{
  if(mp&&typeof mp.seekTo==='function')mp.seekTo(t,true);
  if(v&&Math.abs((v.currentTime||0)-t)>0.6)v.currentTime=t;
 }catch(e){try{if(v)v.currentTime=t;}catch(e2){}}
}
function hidePill(){
 var p=document.getElementById('__axSbPill');
 if(p&&p.parentNode)p.parentNode.removeChild(p);
}
function showPill(titleText,durText,btnText,colorHex,onClick,onDismiss){
 hidePill();
 if(window.__lqPipOn)return;
 var col=colorHex||'#00D400';
 var wrap=document.createElement('div');
 wrap.id='__axSbPill';
 wrap.style.cssText='position:fixed;left:12px;bottom:136px;z-index:2147483645;display:flex;align-items:center;gap:6px;max-width:calc(100vw - 24px);padding:5px 7px 5px 10px;border-radius:999px;border:1px solid rgba(255,255,255,0.20);background:rgba(16,19,28,0.86);color:#fff;font:600 12px/1.15 -apple-system,BlinkMacSystemFont,Roboto,sans-serif;box-shadow:0 8px 22px rgba(0,0,0,0.40);backdrop-filter:blur(16px);-webkit-backdrop-filter:blur(16px);';
 var dot=document.createElement('span');
 dot.style.cssText='width:7px;height:7px;border-radius:999px;background:'+col+';box-shadow:0 0 6px '+col+';flex-shrink:0;';
 var txt=document.createElement('span');
 txt.style.cssText='white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:170px;letter-spacing:-0.1px;';
 txt.textContent=titleText+(durText?(' \u00B7 '+durText):'');
 var act=document.createElement('button');
 act.type='button';
 act.textContent=btnText;
 act.style.cssText='appearance:none;border:1px solid '+col+';background:rgba(255,255,255,0.12);color:#fff;font:700 11.5px/1 -apple-system,BlinkMacSystemFont,Roboto,sans-serif;padding:4px 9px;border-radius:999px;flex-shrink:0;cursor:pointer;';
 act.addEventListener('click',function(ev){ev.preventDefault();ev.stopPropagation();onClick();},true);
 var sx=0;
 wrap.addEventListener('touchstart',function(ev){if(ev.touches&&ev.touches[0])sx=ev.touches[0].clientX;},{passive:true});
 wrap.addEventListener('touchend',function(ev){var t=ev.changedTouches&&ev.changedTouches[0];if(t&&Math.abs(t.clientX-sx)>36){hidePill();if(onDismiss)onDismiss();}},{passive:true});
 wrap.appendChild(dot);wrap.appendChild(txt);wrap.appendChild(act);
 (document.body||document.documentElement).appendChild(wrap);
}
function findAllVisibleBars(){
 var sels=[
  '.ytProgressBarLineProgressBarLine',
  '.ytChapteredProgressBarChapteredPlayerBarRenderer',
  '.ytPlayerProgressBarProgressBar',
  '.progress-bar-line',
  '.ytm-progress-bar-line',
  '.ytp-progress-list',
  '.ytp-chapters-container',
  '.ytp-progress-bar',
  '.ytProgressBarLineHost',
  '.ytPlayerProgressBarDragContainer',
  '.ytPlayerProgressBarHost',
  'yt-progress-bar-line',
  'yt-progress-bar',
  'ytm-progress-bar'
 ];
 var out=[],seen=[];
 function pushCand(el){
  if(!el||seen.indexOf(el)>=0)return;
  var cs=getComputedStyle(el);
  if(cs.display==='none')return;
  var r=el.getBoundingClientRect();
  var h=r.height;
  if(r.width>=40&&h<0.5){
   var bg=el.querySelector('.progress-bar-background,.ytProgressBarLineProgressBarBackground,.ytProgressBarLineProgressBarPlayed,.progress-bar-played');
   if(bg){var br=bg.getBoundingClientRect();if(br.width>=40&&br.height>=1)h=br.height;}
  }
  if(r.width<40||h<0.5||h>72)return;
  seen.push(el);
  out.push({el:el,h:h,w:r.width});
 }
 for(var i=0;i<sels.length;i++){
  var ns=document.querySelectorAll(sels[i]);
  for(var j=0;j<ns.length;j++){pushCand(ns[j]);}
 }
 var bgs=document.querySelectorAll('.progress-bar-background,.ytProgressBarLineProgressBarBackground');
 for(var bi=0;bi<bgs.length;bi++){if(bgs[bi]&&bgs[bi].parentElement)pushCand(bgs[bi].parentElement);}
 if(!out.length){
  var sliders=document.querySelectorAll('[role="slider"], ytm-progress-bar, yt-progress-bar, .ytm-progress-bar');
  for(var k=0;k<sliders.length;k++){
   var sl=sliders[k];
   if(!sl)continue;
   var scs=getComputedStyle(sl);
   if(scs.display==='none')continue;
   var sr=sl.getBoundingClientRect();
   if(sr.width<40||sr.height<1||sr.height>80)continue;
   var best=sl,bestH=sr.height;
   var kids=sl.querySelectorAll('div, span, yt-progress-bar-line');
   for(var c=0;c<kids.length;c++){
    var kr=kids[c].getBoundingClientRect();
    if(kr.width>=sr.width*0.65&&kr.height>=2&&kr.height<=14&&kr.height<=bestH){
     best=kids[c];bestH=kr.height;
    }
   }
   if(seen.indexOf(best)<0){seen.push(best);out.push({el:best,h:bestH,w:sr.width});}
  }
 }
 if(!out.length)return [];
 out.sort(function(a,b){
  var aThin=(a.h<=12)?0:1,bThin=(b.h<=12)?0:1;
  if(aThin!==bThin)return aThin-bThin;
  return b.w-a.w;
 });
 var chosen=[];
 for(var x=0;x<out.length;x++){
  var cand=out[x].el,nested=false;
  for(var y=0;y<chosen.length;y++){
   if(chosen[y].el.contains(cand)||cand.contains(chosen[y].el)){nested=true;break;}
  }
  if(!nested)chosen.push(out[x]);
 }
 return chosen;
}
function parseTimeTxt(t){
 if(!t)return 0;
 var m=String(t).trim().match(/(\d+):(\d{2})(?::(\d{2}))?/);
 if(!m)return 0;
 return m[3]!==undefined?(+m[1]*3600 + +m[2]*60 + +m[3]):(+m[1]*60 + +m[2]);
}
function resolveDuration(v){
 if(v&&isFinite(v.duration)&&v.duration>0)return v.duration;
 try{var mp=document.getElementById('movie_player');if(mp&&typeof mp.getDuration==='function'){var md=mp.getDuration();if(isFinite(md)&&md>0)return md;}}catch(e){}
 try{var ipr=window.ytInitialPlayerResponse;if(ipr&&ipr.videoDetails&&ipr.videoDetails.videoId===window.__axSbId){var ls=Number(ipr.videoDetails.lengthSeconds);if(isFinite(ls)&&ls>0)return ls;}}catch(e){}
 try{var td=document.querySelector('.time-second,.ytp-time-duration');if(td){var pd=parseTimeTxt(td.textContent);if(pd>0)return pd;}}catch(e){}
 return 0;
}
function paintSeekbar(v){
 try{
  var o=window.__axSbOpts,s=window.__axSbSegs;
  if(!o||!o.bar||!s||!s.length)return;
  var dur=resolveDuration(v);
  if(!isFinite(dur)||dur<=0)return;
  var bars=findAllVisibleBars();
  if(!bars.length)return;
  var sig=window.__axSbId+':'+Math.round(dur)+':'+s.length;
  var needPaint=false;
  for(var b=0;b<bars.length;b++){
   var ex=bars[b].el.querySelector(':scope > .__axSbLayer');
   if(!ex||bars[b].el.getAttribute('data-ax-sb-sig')!==sig){needPaint=true;break;}
   if(bars[b].el.lastElementChild!==ex){bars[b].el.appendChild(ex);}
  }
  if(!needPaint&&window.__axSbBarSig===sig)return;
  window.__axSbBarSig=sig;
  for(var b2=0;b2<bars.length;b2++){
   var bar=bars[b2].el,barH=bars[b2].h;
   var oldLayers=bar.querySelectorAll('.__axSbLayer,.__axSbMark');
   for(var i=0;i<oldLayers.length;i++){oldLayers[i].parentNode&&oldLayers[i].parentNode.removeChild(oldLayers[i]);}
   var bcs=getComputedStyle(bar);
   if(bcs.position==='static')bar.style.setProperty('position','relative','important');
   if(bcs.display==='inline')bar.style.setProperty('display','block','important');
   bar.setAttribute('data-ax-sb-sig',sig);
   var layer=document.createElement('div');
   layer.className='__axSbLayer sb-ax-layer';
   layer.setAttribute('data-ax-sb','1');
   var layerVPos=barH>10?'top:50%!important;transform:translateY(-50%)!important;height:4px!important;':'top:0!important;bottom:0!important;height:100%!important;min-height:3px!important;';
   layer.style.cssText='position:absolute!important;left:0!important;right:0!important;width:100%!important;'+layerVPos+'pointer-events:none!important;z-index:2147483640!important;overflow:visible!important;display:block!important;visibility:inherit!important;opacity:inherit;background:transparent!important;';
   for(var k=0;k<s.length;k++){
    var seg=s[k];
    var col=seg.c||'#00D400';
    var lPct=Math.max(0,Math.min(100,(seg.s/dur)*100));
    var wPct=Math.max(0.8,Math.min(100-lPct,((seg.e-seg.s)/dur)*100));
    var m=document.createElement('div');
    m.className='__axSbMark sb-ax-mark';
    m.setAttribute('data-ax-sb','1');
    m.style.cssText='position:absolute!important;top:0!important;bottom:0!important;left:'+lPct.toFixed(2)+'%!important;width:'+wPct.toFixed(2)+'%!important;min-width:3px!important;background:'+col+'!important;background-color:'+col+'!important;opacity:0.98!important;visibility:inherit!important;display:block!important;pointer-events:none!important;border-radius:2px!important;box-shadow:0 0 0 0.5px rgba(0,0,0,0.45)!important;';
    layer.appendChild(m);
   }
   bar.appendChild(layer);
  }
 }catch(e){}
}
function bindVideoEvents(v){
 if(!v||v.__axSbBound)return;
 v.__axSbBound=1;
 var onMeta=function(){paintSeekbar(v);requestAnimationFrame(function(){paintSeekbar(v);});};
 v.addEventListener('loadedmetadata',onMeta,true);
 v.addEventListener('loadeddata',onMeta,true);
 v.addEventListener('canplay',onMeta,true);
 v.addEventListener('playing',onMeta,true);
 v.addEventListener('durationchange',onMeta,true);
 v.addEventListener('timeupdate',function(){if(!window.__axSbBarSig)paintSeekbar(v);},true);
}
function tick(){
 try{
  var s=window.__axSbSegs,o=window.__axSbOpts;
  if(!s||!s.length||!o)return;
  if(window.__lqPipOn){hidePill();return;}
  var curId=getVid();
  if(!curId||!window.__axSbId||curId!==window.__axSbId){hidePill();return;}
  if(!o.shorts&&location.pathname.indexOf('/shorts/')===0){hidePill();return;}
  if(isWhitelisted()){hidePill();return;}
  if(window.__axSbEnsureMut)window.__axSbEnsureMut();
  var v=activeVideo();
  if(v)bindVideoEvents(v);
  paintSeekbar(v);
  if(!v||!isFinite(v.currentTime)||v.paused||v.ended)return;
  var now=Date.now();
  if(window.__axSbUndo&&now>window.__axSbUndo.until){window.__axSbUndo=null;if(window.__axSbManIdx<0)hidePill();}
  var t=v.currentTime,inMan=-1;
  for(var i=0;i<s.length;i++){
   var seg=s[i],k=window.__axSbId+':'+i;
   if(seg.a==='show')continue;
   if(t>=seg.s&&t<seg.e-0.35){
    if(seg.a==='skip'){
     if(o.once&&window.__axSbDone[k])continue;
     window.__axSbDone[k]=1;
     var backTo=seg.s,durS=Math.max(0,seg.e-seg.s);
     seekTo(v,seg.e);
     try{if(window.AurexMedia&&window.AurexMedia.sbSkipped)window.AurexMedia.sbSkipped(seg.l||'Sponsor',durS,!!o.toast,backTo,seg.e,seg.cat||'sponsor',seg.u||'');}catch(e){}
     if(o.toast&&o.domToast!==false){
      window.__axSbUndo={t:backTo,k:k,until:now+4500};
      window.__axSbManIdx=-1;
      showPill('Skipped '+(seg.l||'Sponsor'),fmtDur(durS),'Undo',seg.c,function(){
       window.__axSbDone[k]=1;
       window.__axSbUndo=null;
       hidePill();
       seekTo(v,backTo);
      },function(){window.__axSbUndo=null;});
     }
     return;
    }else if(seg.a==='manual'){
     inMan=i;
     if(o.domToast!==false&&window.__axSbManIdx!==i){
      window.__axSbManIdx=i;
      window.__axSbUndo=null;
      (function(segRef,idxRef){
       showPill(segRef.l||'Segment',fmtDur(segRef.e-segRef.s),'Skip',segRef.c,function(){
        window.__axSbDone[window.__axSbId+':'+idxRef]=1;
        window.__axSbManIdx=-1;
        hidePill();
        seekTo(v,segRef.e);
        try{if(window.AurexMedia&&window.AurexMedia.sbSkipped)window.AurexMedia.sbSkipped(segRef.l||'Sponsor',Math.max(0,segRef.e-segRef.s),!!o.toast,segRef.s,segRef.e,segRef.cat||'sponsor',segRef.u||'');}catch(e){}
       },function(){window.__axSbManIdx=-1;});
      })(seg,i);
     }
     break;
    }
   }
  }
  if(o.domToast===false){hidePill();}
  else if(inMan<0&&window.__axSbManIdx>=0){window.__axSbManIdx=-1;if(!window.__axSbUndo)hidePill();}
 }catch(e){}
}
var repaint=function(){var v=activeVideo();if(v)bindVideoEvents(v);paintSeekbar(v);};
window.__axSbTick=tick;
window.__axSbRepaint=repaint;
var mutTm=0;
function ensureMut(){
 try{
  var target=document.getElementById('movie_player')||document.querySelector('.html5-video-player')||document.body||document.documentElement;
  if(!target)return;
  if(window.__axSbMut&&window.__axSbMutTarget===target)return;
  if(window.__axSbMut){try{window.__axSbMut.disconnect();}catch(e){}}
  window.__axSbMut=new MutationObserver(function(){
   if(document.hidden||mutTm)return;
   mutTm=setTimeout(function(){mutTm=0;if(!document.hidden)repaint();},250);
  });
  window.__axSbMutTarget=target;
  window.__axSbMut.observe(target,{childList:true,subtree:true});
 }catch(e){}
}
window.__axSbEnsureMut=ensureMut;
ensureMut();
if(!document.body){document.addEventListener('DOMContentLoaded',function(){ensureMut();repaint();},{once:true});}
window.addEventListener('yt-navigate-finish',function(){window.__axSbBarSig='';ensureMut();repaint();requestAnimationFrame(repaint);setTimeout(repaint,120);setTimeout(repaint,320);},true);
var fastTouchRepaint=function(){if(!document.hidden){repaint();setTimeout(repaint,140);}};
document.addEventListener('pointerdown',fastTouchRepaint,true);
document.addEventListener('click',fastTouchRepaint,true);
repaint();requestAnimationFrame(repaint);setTimeout(repaint,90);setTimeout(repaint,260);setTimeout(repaint,650);tick();
if(window.__axSbTimer)clearInterval(window.__axSbTimer);
var burstEnd=Date.now()+2200;
function guardedTick(){
 if(document.hidden)return;
 var v=activeVideo();
 if(!v||v.paused||v.ended)return;
 tick();
}
window.__axSbGuardedTick=guardedTick;
window.__axSbTimer=setInterval(function(){guardedTick();if(Date.now()>burstEnd){clearInterval(window.__axSbTimer);window.__axSbTimer=setInterval(guardedTick,350);}},120);
}catch(e){}})();''';

  bool enabled = true;
  bool showToast = true;
  bool showSeekbar = true;
  bool skipOnce = true;
  bool skipShorts = true;
  String serverUrl = defaultServer;
  double minDurationSec = 1.0;
  final List<String> allowlistedChannels = [];
  int skippedCount = 0;
  double timeSavedSec = 0.0;
  final Map<String, SbAction> actions = {for (final c in SbCategory.all) c.id: c.defaultAction};
  final Map<String, List<SbSegment>> _cache = {};
  final Map<String, Future<List<SbSegment>>> _inFlight = {};
  int _lastPrewarmMs = 0;
  Timer? _saveDebounce;

  /// Pre-warms DNS + TLS keep-alive connection to the SponsorBlock server so
  /// segment fetches start with zero handshake delay when a video opens.
  void prewarmConnection() {
    if (!enabled) return;
    final now = DateTime.now().millisecondsSinceEpoch;
    if (now - _lastPrewarmMs < 90000) return;
    _lastPrewarmMs = now;
    final base = normalizeServerUrl(serverUrl);
    unawaited(AurexHttp.shared.head(Uri.parse('$base/api/status')).timeout(const Duration(seconds: 3)).then((_) {}, onError: (_) {}));
  }

  static String normalizeServerUrl(String raw) {
    var s = raw.trim();
    if (s.isEmpty) return defaultServer;
    while (s.endsWith('/')) {
      s = s.substring(0, s.length - 1);
    }
    return s.toLowerCase().startsWith('https://') ? s : defaultServer;
  }

  static String normalizeChannel(String raw) =>
      raw.trim().replaceFirst(RegExp(r'^@+'), '').toLowerCase();

  static String formatTimeSaved(double totalSec) {
    final s = totalSec.round().clamp(0, 1 << 30);
    if (s < 60) return '${s}s';
    final m = s ~/ 60;
    if (m < 60) return '${m}m ${s % 60}s';
    return '${m ~/ 60}h ${m % 60}m';
  }

  static String formatSegmentDuration(double sec) {
    final s = sec.round().clamp(1, 36000);
    if (s < 60) return '${s}s';
    final m = s ~/ 60;
    final rem = s % 60;
    return rem == 0 ? '${m}m' : '${m}m ${rem}s';
  }

  Future<void> load() async {
    final sp = await AurexPrefs.get();
    enabled = sp.getBool('sb_enabled') ?? true;
    showToast = sp.getBool('sb_toast') ?? true;
    showSeekbar = sp.getBool('sb_seekbar') ?? true;
    skipOnce = sp.getBool('sb_skip_once') ?? true;
    skipShorts = sp.getBool('sb_skip_shorts') ?? true;
    serverUrl = normalizeServerUrl(sp.getString('sb_server') ?? defaultServer);
    minDurationSec = (sp.getDouble('sb_min_dur') ?? 1.0).clamp(0.5, 15.0);
    skippedCount = sp.getInt('sb_count') ?? 0;
    timeSavedSec = sp.getDouble('sb_saved') ?? 0.0;
    allowlistedChannels
      ..clear()
      ..addAll((sp.getStringList('sb_allow_channels') ?? const []).map(normalizeChannel).where((e) => e.isNotEmpty));
    final raw = sp.getString('sb_actions');
    if (raw != null && raw.isNotEmpty) {
      try {
        final m = jsonDecode(raw) as Map;
        for (final c in SbCategory.all) {
          if (m[c.id] is String) actions[c.id] = SbAction.fromCode(m[c.id] as String);
        }
      } catch (_) {}
    }
  }

  Future<void> save() async {
    _saveDebounce?.cancel();
    final sp = await AurexPrefs.get();
    await sp.setBool('sb_enabled', enabled);
    await sp.setBool('sb_toast', showToast);
    await sp.setBool('sb_seekbar', showSeekbar);
    await sp.setBool('sb_skip_once', skipOnce);
    await sp.setBool('sb_skip_shorts', skipShorts);
    await sp.setString('sb_server', serverUrl);
    await sp.setDouble('sb_min_dur', minDurationSec);
    await sp.setStringList('sb_allow_channels', allowlistedChannels);
    await sp.setInt('sb_count', skippedCount);
    await sp.setDouble('sb_saved', timeSavedSec);
    await sp.setString('sb_actions', jsonEncode({for (final e in actions.entries) e.key: e.value.code}));
  }

  String buildWebInjectScript(String videoId, List<SbSegment> segments, {bool domToast = false, bool onlyIfMissing = false}) {
    final segArr = segments
        .where((s) => actionOf(s.category) != SbAction.off)
        .map((s) => {
              's': s.startSec,
              'e': s.endSec,
              'l': s.label,
              'a': actionOf(s.category).code,
              'c': s.hexColor,
              'cat': s.category,
              'u': s.uuid,
            })
        .toList();
    final opts = {
      'toast': showToast,
      'domToast': domToast,
      'bar': showSeekbar,
      'once': skipOnce,
      'shorts': skipShorts,
      'wl': allowlistedChannels,
    };
    return _injectTemplateJs
        .replaceFirst('__SB_VID__', jsonEncode(videoId))
        .replaceFirst('__SB_SEGS__', jsonEncode(segArr))
        .replaceFirst('__SB_OPTS__', jsonEncode(opts))
        .replaceFirst('__SB_OIM__', onlyIfMissing ? 'true' : 'false');
  }

  String exportJson() => const JsonEncoder.withIndent('  ').convert({
        'enabled': enabled,
        'showToast': showToast,
        'showSeekbar': showSeekbar,
        'skipOnce': skipOnce,
        'skipShorts': skipShorts,
        'serverUrl': serverUrl,
        'minDurationSec': minDurationSec,
        'allowlistedChannels': allowlistedChannels,
        'actions': {for (final e in actions.entries) e.key: e.value.code},
      });

  bool importJson(String raw) {
    try {
      final obj = jsonDecode(raw);
      if (obj is! Map) return false;
      if (obj['enabled'] is bool) enabled = obj['enabled'] as bool;
      if (obj['showToast'] is bool) showToast = obj['showToast'] as bool;
      if (obj['showSeekbar'] is bool) showSeekbar = obj['showSeekbar'] as bool;
      if (obj['skipOnce'] is bool) skipOnce = obj['skipOnce'] as bool;
      if (obj['skipShorts'] is bool) skipShorts = obj['skipShorts'] as bool;
      if (obj['serverUrl'] is String) serverUrl = normalizeServerUrl(obj['serverUrl'] as String);
      if (obj['minDurationSec'] is num) minDurationSec = (obj['minDurationSec'] as num).toDouble().clamp(0.5, 15.0);
      if (obj['allowlistedChannels'] is List) {
        allowlistedChannels
          ..clear()
          ..addAll((obj['allowlistedChannels'] as List).map((e) => normalizeChannel(e.toString())).where((e) => e.isNotEmpty));
      }
      if (obj['actions'] is Map) {
        final am = obj['actions'] as Map;
        for (final c in SbCategory.all) {
          if (am[c.id] is String) actions[c.id] = SbAction.fromCode(am[c.id] as String);
        }
      }
      _cache.clear();
      unawaited(save());
      return true;
    } catch (_) {
      return false;
    }
  }

  void resetConfig({bool keepStats = false}) {
    enabled = true;
    showToast = true;
    showSeekbar = true;
    skipOnce = true;
    skipShorts = true;
    serverUrl = defaultServer;
    minDurationSec = 1.0;
    allowlistedChannels.clear();
    for (final c in SbCategory.all) {
      actions[c.id] = c.defaultAction;
    }
    if (!keepStats) {
      skippedCount = 0;
      timeSavedSec = 0.0;
    }
    _cache.clear();
    unawaited(save());
  }

  void clearCache() => _cache.clear();

  void addAllowlistedChannel(String raw) {
    final norm = normalizeChannel(raw);
    if (norm.isEmpty || allowlistedChannels.contains(norm)) return;
    allowlistedChannels.add(norm);
    unawaited(save());
  }

  void removeAllowlistedChannel(String ch) {
    allowlistedChannels.remove(ch);
    unawaited(save());
  }

  void _scheduleSave() {
    _saveDebounce?.cancel();
    _saveDebounce = Timer(const Duration(milliseconds: 900), () => unawaited(save()));
  }

  SbAction actionOf(String catId) => actions[catId] ?? SbAction.off;
  void cycleCategory(String catId) {
    actions[catId] = actionOf(catId).next();
    unawaited(save());
  }

  void recordSkip(double secondsSaved) {
    skippedCount++;
    timeSavedSec += secondsSaved.clamp(0.0, 1800.0);
    _scheduleSave();
  }

  void resetStats() {
    skippedCount = 0;
    timeSavedSec = 0.0;
    unawaited(save());
  }

  static String? extractYoutubeVideoId(String url) {
    final u = Uri.tryParse(url.trim());
    if (u == null) return null;
    final host = u.host.toLowerCase().replaceFirst(_wwwRe, '');
    if (host == 'youtu.be') {
      final seg = u.pathSegments.isNotEmpty ? u.pathSegments.first : '';
      return _vidRe.hasMatch(seg) ? seg : null;
    }
    if (!host.endsWith('youtube.com') && !host.endsWith('youtube-nocookie.com')) return null;
    final v = u.queryParameters['v'];
    if (v != null && _vidRe.hasMatch(v)) return v;
    if (u.pathSegments.length >= 2 &&
        (u.pathSegments.first == 'shorts' || u.pathSegments.first == 'embed' || u.pathSegments.first == 'live' || u.pathSegments.first == 'v')) {
      final cand = u.pathSegments[1];
      if (_vidRe.hasMatch(cand)) return cand;
    }
    return null;
  }

  List<SbSegment>? peekSegments(String videoId) => _cache[videoId];

  List<SbSegment> _parseSegmentList(List<dynamic> rawList) {
    final seen = <String>{};
    final out = <SbSegment>[];
    for (final s in rawList.whereType<Map>()) {
      final pair = (s['segment'] as List?) ?? const [];
      if (pair.length < 2) continue;
      final start = (pair[0] as num?)?.toDouble() ?? 0.0;
      final end = (pair[1] as num?)?.toDouble() ?? 0.0;
      if (start < 0.0 || end - start < minDurationSec) continue;
      final uuid = (s['UUID'] as String?) ?? '${start}_$end';
      if (!seen.add(uuid)) continue;
      out.add(SbSegment(
        uuid: uuid,
        category: (s['category'] as String?) ?? 'sponsor',
        startSec: start,
        endSec: end,
      ));
    }
    out.sort((a, b) => a.startSec.compareTo(b.startSec));
    return out;
  }

  Future<List<SbSegment>> fetchSegments(String videoId) {
    if (!enabled || !_vidRe.hasMatch(videoId)) return Future.value(const []);
    final hit = _cache[videoId];
    if (hit != null) return Future.value(hit);
    final pending = _inFlight[videoId];
    if (pending != null) return pending;
    final future = _fetchSegmentsInner(videoId);
    _inFlight[videoId] = future;
    return future.whenComplete(() {
      if (identical(_inFlight[videoId], future)) {
        _inFlight.remove(videoId);
      }
    });
  }

  Future<List<SbSegment>> _fetchSegmentsInner(String videoId) async {
    try {
      final activeCats = SbCategory.all.where((c) => actionOf(c.id) != SbAction.off).map((c) => c.id).toList();
      if (activeCats.isEmpty) return const [];
      final base = normalizeServerUrl(serverUrl);
      final catsParam = Uri.encodeQueryComponent(jsonEncode(activeCats));
      // 6-hex-char SHA-256 prefix (3 bytes, supported by SponsorBlock 4..32 hex spec):
      // ~256x smaller payload (~400B vs ~100KB) while preserving k-anonymity privacy.
      final ffi = AurexRustCoreFfi.instance;
      if (!ffi.isAvailable) ffi.init();
      final hex = ffi.sha256HexString(videoId);
      if (hex == null || hex.length < 6) {
        final directUri = Uri.parse('$base/api/skipSegments?videoID=$videoId&categories=$catsParam');
        final resDirect = await AurexHttp.shared.get(directUri).timeout(const Duration(milliseconds: 3800));
        if (resDirect.statusCode == 404) {
          _putCache(videoId, const []);
          return const [];
        }
        if (resDirect.statusCode == 200) {
          final arr = jsonDecode(resDirect.body);
          final out = arr is List ? _parseSegmentList(arr) : const <SbSegment>[];
          _putCache(videoId, out);
          return out;
        }
        return const [];
      }
      final prefix = hex.substring(0, 6);
      final prefixUri = Uri.parse('$base/api/skipSegments/$prefix?categories=$catsParam');
      final res = await AurexHttp.shared.get(prefixUri).timeout(const Duration(milliseconds: 3800));

      if (res.statusCode == 404) {
        _putCache(videoId, const []);
        return const [];
      }

      List<SbSegment> out = const [];
      if (res.statusCode == 200) {
        final arr = jsonDecode(res.body);
        if (arr is List) {
          final rawSegs = <dynamic>[];
          for (final item in arr.whereType<Map>()) {
            final itemId = item['videoID'];
            final segs = (item['segments'] as List?) ?? const [];
            if (itemId == videoId) {
              rawSegs.addAll(segs);
            } else if (itemId is String && _vidRe.hasMatch(itemId) && !_cache.containsKey(itemId)) {
              _putCache(itemId, _parseSegmentList(segs));
            }
          }
          out = _parseSegmentList(rawSegs);
        }
        _putCache(videoId, out);
        return out;
      }

      // Fallback to direct videoID endpoint ONLY on 5xx server error
      if (res.statusCode >= 500) {
        final directUri = Uri.parse('$base/api/skipSegments?videoID=$videoId&categories=$catsParam');
        try {
          final res2 = await AurexHttp.shared.get(directUri).timeout(const Duration(milliseconds: 3800));
          if (res2.statusCode == 404) {
            _putCache(videoId, const []);
            return const [];
          }
          if (res2.statusCode == 200) {
            final arr2 = jsonDecode(res2.body);
            if (arr2 is List) {
              out = _parseSegmentList(arr2);
            }
            _putCache(videoId, out);
            return out;
          }
        } catch (_) {}
      }

      return out;
    } catch (_) {
      // Do not cache empty on transient network/timeout errors
      return const [];
    }
  }

  void _putCache(String videoId, List<SbSegment> segs) {
    if (_cache.length >= 160) _cache.remove(_cache.keys.first);
    _cache[videoId] = segs;
  }

  void dispose() => _saveDebounce?.cancel();
}
