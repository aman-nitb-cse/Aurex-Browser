package com.aurex.browser

/**
 * Ported from Aurex native engine: unified HTML5 / YouTube / SPA inline video + PiP controller
 * exposing `window.__lqPip` and fullscreen interception (`window.AurexMedia.fullscreen()`).
 */
internal object AurexPipScripts {
private val PIP_JS_P1 = """(function(){
if(window.__lqPip)return;
var ATTR='data-lq-pip',ANC='data-lq-pip-a';
var vid=null,st=null,last=null,sig='',asig='',pipOn=false,audioPipOn=false,userPaused=false,audioUserPaused=false,marked=[];
var mediaEls=[],lastAudio=null,msHandlers={};
var kidAst=null,kidAstAt=0;
var retUntil=0,retStart=0,retVid=null,retPlay=false,lastPlayAt=0,pipTransUntil=0,skipLoadUntil=0,skipAt=0,skipSawLoad=false,skipBefore=null,lastCreatedMeta=null,lastCreatedMetaAt=0,spMsT='',spMsAt=0,spRawMsT='',spRawMsAt=0,spDomT='',spDomAt=0,spDocT='',spDocAt=0,spDomArt='',spDomArtAt=0,spMsArt='',spMsArtAt=0,spNetT='',spNetAr='',spNetArt='',spNetAt=0;
var hold=false,holdVid=null,syncVid=null,syncIv=0;
var isTop=(window===window.top);
if(!isTop&&(innerWidth<160||innerHeight<90))return;
var kids=[],kidRoute=null,frameMode=false,kidInfo='',kidInfoAt=0,kidQ='',kidQAt=0,kidCaps='',kidCapsAt=0;
function frameElOf(win){
try{
var fs=document.getElementsByTagName('iframe');
for(var i=0;i<fs.length;i++){if(fs[i].contentWindow===win)return fs[i];}
}catch(e){}
return null;
}
function kidState(onlyRoute){
var now=Date.now(),b=null;
for(var i=0;i<kids.length;i++){
var k=kids[i];
if(now-k.t>6000)continue;
if(onlyRoute&&k.win!==kidRoute)continue;
if(!b||(k.s===1&&b.s!==1)||(k.s===b.s&&k.t>=b.t))b=k;
}
return b;
}
function pickKid(pv,any){
var now=Date.now(),best=null,ba=-1;
for(var i=0;i<kids.length;i++){
var k=kids[i];
if(now-k.t>6000)continue;
if(any?k.s===0:k.s!==1)continue;
var el=frameElOf(k.win);if(!el)continue;
var a=area(el);if(a>ba){ba=a;best={k:k,el:el};}
}
if(best&&pv&&area(pv)>=ba/1.3)return null;
return best;
}
function fwd(f,a){
if(!(frameMode&&pipOn&&kidRoute))return false;
try{kidRoute.postMessage({lq:1,t:'cmd',f:f,a:a||[]},'*');}catch(e){}
return true;
}
function emit(s,w,h,a,d){
if(isTop){window.AurexMedia.vstate(s,w,h,!!a,d||0);}
else{try{window.parent.postMessage({lq:1,t:'st',s:s,w:w,h:h,a:!!a,d:d||0,pip:pipOn?1:0},'*');}catch(e){}}
}
window.addEventListener('message',function(e){
var d=e.data;if(!d||d.lq!==1)return;
try{
if(d.t==='st'){
var k=null;
for(var i=0;i<kids.length;i++){if(kids[i].win===e.source){k=kids[i];break;}}
if(!k){k={win:e.source};kids.push(k);}
k.s=d.s;k.w=d.w;k.h=d.h;k.a=!!d.a;k.d=d.d||0;k.pip=d.pip?1:0;k.t=Date.now();
if(pipOn&&frameMode&&e.source===kidRoute&&!k.pip){try{kidRoute.postMessage({lq:1,t:'enter',a:!userPaused},'*');}catch(xe){}}
report();
}else if(d.t==='info'){
kidInfo=d.v;kidInfoAt=Date.now();
if(!isTop)window.parent.postMessage(d,'*');
}else if(d.t==='quals'){
kidQ=d.v;kidQAt=Date.now();
if(!isTop)window.parent.postMessage(d,'*');
}else if(d.t==='caps'){
kidCaps=d.v;kidCapsAt=Date.now();
if(!isTop)window.parent.postMessage(d,'*');
}else if(d.t==='subdata'){
if(isTop){try{window.AurexMedia&&window.AurexMedia.subData&&window.AurexMedia.subData(String(d.id||''),String(d.v||''));}catch(x2){}}
else window.parent.postMessage(d,'*');
}else if(d.t==='ast'){
kidAst=d;kidAstAt=Date.now();
if(isTop)reportAudio();else window.parent.postMessage(d,'*');
}else if(d.t==='resumed'){
if(isTop){
 try{
  if(window.__axResumeGen===d.gen&&!window.__axResumeEntered){
   window.__axResumeEntered=true;
   var okR=enter(true);
   var doneR=function(){try{if(window.AurexMedia&&window.AurexMedia.resumeReady)window.AurexMedia.resumeReady(!!okR,d.gen);}catch(x5){}};
   try{requestAnimationFrame(function(){requestAnimationFrame(doneR);});}catch(x6){setTimeout(doneR,40);}
  }
 }catch(x3){}
}else{try{window.parent.postMessage(d,'*');}catch(x4){}}
}else if(!isTop&&e.source===window.parent){
if(d.t==='enter')enter(!!d.a);
else if(d.t==='exit')exit();
else if(d.t==='resume'){autoResumeFrame(Number(d.sec)||0,Number(d.spd)||1,d.gen||0);}
else if(d.t==='cmd'&&typeof d.f==='string'&&/^(enter|exit|toggle|pause|resume|seek|seekAbs|rate|mute|fit|setPlay|setQuality|setCaption|syncYtCaption|fetchCaption|setSource|revive|nextTrack|prevTrack|armTransition)$/.test(d.f)&&window.__lqPip&&typeof window.__lqPip[d.f]==='function')window.__lqPip[d.f].apply(null,Array.isArray(d.a)?d.a:[]);
}
}catch(x){}
},false);
function autoResumeFrame(targetSec,spd,gen){
try{
 function fwdKids(){
  var fs=document.getElementsByTagName('iframe');
  for(var fi=0;fi<fs.length;fi++){
   try{
    var fr=fs[fi];
    if(!fr.__axResLoadHook){
     fr.__axResLoadHook=gen;
     fr.addEventListener('load',function(){try{this.contentWindow.postMessage({lq:1,t:'resume',sec:targetSec,spd:spd,gen:gen},'*');}catch(el){}},{passive:true});
    }
    fr.contentWindow.postMessage({lq:1,t:'resume',sec:targetSec,spd:spd,gen:gen},'*');
   }catch(e){}
  }
 }
 fwdKids();
 if(window.__axKidResGen===gen)return;
 window.__axKidResGen=gen;
 var tries=0,seeked=false,notified=false,mo=null;
 function stopMo(){if(mo){try{mo.disconnect();}catch(e){}mo=null;}}
 function notifyUp(){
  if(notified)return;
  notified=true;stopMo();
  try{report();pushKidInfo();}catch(e){}
  try{if(!isTop)window.parent.postMessage({lq:1,t:'resumed',gen:gen},'*');}catch(e){}
 }
 function clickPlayBtn(){
  try{if(typeof window.jwplayer==='function'){var j=window.jwplayer();if(j&&j.play){j.play(true);return;}}}catch(e){}
  try{if(window.videojs&&window.videojs.getAllPlayers){var vp=window.videojs.getAllPlayers();if(vp&&vp[0]&&vp[0].play){vp[0].play();return;}}}catch(e){}
  var sels=['.vjs-big-play-button','.vjs-poster','.jw-icon-display','.jw-display-icon-container','.jw-preview','.plyr__control--overlaid','[data-plyr="play"]','.plyr__poster','.art-state','.dplayer-play-icon','.fp-play','.player-poster','.play-overlay','.play_btn','[class*="play-btn" i]','[class*="playBtn" i]','[class*="play-button" i]','button[aria-label*="Play" i]','[role="button"][aria-label*="Play" i]'];
  for(var i=0;i<sels.length;i++){
   var el=document.querySelector(sels[i]);
   if(el){var r=el.getBoundingClientRect();if(r.width>=18&&r.height>=18){try{el.click();}catch(e){}return;}}
  }
 }
 function applyOnVideo(v){
  if(!v)return false;
  try{if(v.preload==='none'||v.preload==='metadata')v.preload='auto';}catch(e){}
  try{if(v.muted&&v.volume>0)v.muted=false;}catch(e){}
  if(targetSec>1.5&&!seeked&&v.readyState>=1){
   seeked=true;
   if(Math.abs((v.currentTime||0)-targetSec)>=4.0){try{v.currentTime=targetSec;}catch(e){}}
  }
  if(spd&&spd!==1){try{v.playbackRate=spd;}catch(e){}}
  if(v.paused&&!v.ended){doPlay(v);}
  var activeNow=(!v.paused&&!v.ended&&v.readyState>=2)||(!v.paused&&!v.ended&&v.readyState>=1&&tries>=5);
  if(activeNow&&(targetSec<=1.5||seeked||tries>=4)){notifyUp();return true;}
  return false;
 }
 function step(){
  if(window.__axKidResGen!==gen||notified){stopMo();return;}
  tries++;
  var v=cur()||document.querySelector('video');
  if(v){
   if(!v.__axResHook){
    v.__axResHook=gen;
    var onEv=function(){if(window.__axKidResGen===gen&&!notified)applyOnVideo(v);};
    v.addEventListener('loadedmetadata',onEv,{passive:true});
    v.addEventListener('canplay',onEv,{passive:true});
    v.addEventListener('playing',onEv,{passive:true});
   }
   if(applyOnVideo(v))return;
  }
  if(tries===1||tries%4===0){
   clickPlayBtn();
   fwdKids();
  }
  if(tries<95)setTimeout(step,tries<12?100:240);else stopMo();
 }
 try{
  if(document.documentElement){
   mo=new MutationObserver(function(){
    if(window.__axKidResGen!==gen||notified){stopMo();return;}
    var vm=cur()||document.querySelector('video');
    if(vm)applyOnVideo(vm);
    fwdKids();
   });
   mo.observe(document.documentElement,{childList:true,subtree:true});
  }
 }catch(em){}
 step();
}catch(e){}
}
function area(v){
var r=v.getBoundingClientRect();
var w=Math.max(0,Math.min(r.right,innerWidth)-Math.max(r.left,0));
var h=Math.max(0,Math.min(r.bottom,innerHeight)-Math.max(r.top,0));
return w*h;
}
function findVideosDeep(root,depth,out){
if(!out)out=[];
if(!root||depth>4||out.length>=24)return out;
try{
var vs=root.querySelectorAll?root.querySelectorAll('video'):[];
for(var i=0;i<vs.length;i++){if(out.indexOf(vs[i])<0)out.push(vs[i]);}
var all=root.querySelectorAll?root.querySelectorAll('*'):[];
var lim=Math.min(all.length,300);
for(var j=0;j<lim;j++){
if(all[j].shadowRoot)findVideosDeep(all[j].shadowRoot,depth+1,out);
}
}catch(e){}
return out;
}
function isYoutubeBrowseFeed(){
try{
var h=(location.hostname||'').toLowerCase();
if(h==='music.youtube.com')return false;
if(h!=='youtube.com'&&h!=='m.youtube.com'&&h!=='www.youtube.com'&&!h.endsWith('.youtube.com'))return false;
var p=(location.pathname||'/').toLowerCase();
if(p.indexOf('/watch')===0||p.indexOf('/shorts')===0||p.indexOf('/live')===0||p.indexOf('/embed')===0||p.indexOf('/clip')===0)return false;
return true;
}catch(e){return false;}
}
function isDecorativeVid(v){
try{
if(!v||v.tagName!=='VIDEO')return true;
if(isYoutubeBrowseFeed())return true;
if(pipOn&&v===vid)return false;
var fsEl=document.fullscreenElement||document.webkitFullscreenElement;
var inFs=!!(fsEl&&(fsEl===v||(fsEl.contains&&fsEl.contains(v))));
if(v.closest&&v.closest('ytm-video-preview,ytm-video-preview-renderer,ytd-video-preview,#inline-preview-player,.ytm-inline-preview-player,.vjs-ad-playing,.jw-flag-ads,.ima-ad-container,[class*="inline-preview" i],[class*="feed-preview" i],[class*="hover-preview" i],[class*="hero-video" i],[class*="background-video" i],[class*="bg-video" i],[class*="ambient-video" i],[class*="ad-container" i],[class*="ad-slot" i],[data-ad],[data-ad-slot]'))return true;
var mp=document.getElementById('movie_player')||document.getElementById('shorts-player');
if(mp&&mp.contains&&mp.contains(v)){
if(mp.classList&&(mp.classList.contains('ad-showing')||mp.classList.contains('ad-interrupting')))return true;
if(v.closest&&v.closest('ytm-video-preview,ytm-video-preview-renderer,ytd-video-preview,#inline-preview-player,.ytm-inline-preview-player,ytm-rich-item-renderer,ytm-video-with-context-renderer,ytm-compact-video-renderer,ytd-rich-item-renderer'))return true;
return false;
}
if((v.videoWidth>0&&v.videoWidth<240)||(v.videoHeight>0&&v.videoHeight<160))return true;
var rl=(v.getAttribute('role')||'').toLowerCase();
if(v.getAttribute('aria-hidden')==='true'||rl==='presentation'||rl==='img'||rl==='none')return true;
var src=(v.currentSrc||v.getAttribute('src')||'').toLowerCase();
if(src&&/(tenor\.com|giphy\.com|twimg\.com\/tweet_video|lottiefiles\.com|lordicon\.com|doubleclick\.net|googlesyndication\.com|imasdk\.googleapis\.com|\.(?:gif|gifv|apng)(?:[?#]|$))/.test(src))return true;
if(src&&/(?:\/|[-_])(?:bg-?vid|background|ambient|decorative|hero|banner|promo|showcase|spinner|loader|sticker|emoji|hover-?preview|inline-?preview|feed-?preview|storyboard|sprite)(?:\/|[-_.]|$)/.test(src))return true;
var inRealP=inFs||!!(v.controls||(v.closest&&v.closest('.html5-video-player,.jwplayer,.video-js,video-js,.plyr,.artplayer-app,.dplayer,.xgplayer,.shaka-video-container,.clappr-player,[data-plyr],.vjs-tech,mux-player,media-controller,[data-testid*="videoplayer" i],[class*="video-player" i]')));
var silent=!!(v.muted||v.volume<0.01);
var noAudio=(typeof v.webkitAudioDecodedByteCount==='number'&&v.currentTime>1.0&&v.webkitAudioDecodedByteCount===0);
var effectivelySilent=silent||noAudio;
var dur=v.duration;
var isShortsHost=location.hostname.indexOf('youtube.com')>=0&&location.pathname.indexOf('/shorts')===0;
if(isFinite(dur)&&dur>0&&dur<10.0&&!isShortsHost&&!(inRealP&&!effectivelySilent&&v.__axUserEngaged))return true;
if(v.loop&&isFinite(dur)&&dur>0&&dur<25.0&&effectivelySilent)return true;
var cid='';
try{
var n=v,dep=0;
while(n&&n.nodeType===1&&dep<5){
cid+=' '+(typeof n.className==='string'?n.className:'')+' '+(n.id||'');
n=n.parentElement;dep++;
}
cid=cid.toLowerCase();
}catch(ec){}
if(/(?:^|[\s_-])(ad-video|preroll|midroll|sponsor-video)(?:$|[\s_-])/.test(cid))return true;
var cs=null;
try{cs=getComputedStyle(v);}catch(ecs){}
if(cs&&!inFs){
if(cs.pointerEvents==='none'&&!inRealP)return true;
if(parseInt(cs.zIndex,10)<0&&!inRealP)return true;
var isBgCover=(cs.objectFit==='cover'&&(cs.position==='fixed'||cs.position==='absolute'||parseInt(cs.zIndex,10)<0||cs.pointerEvents==='none'));
if(isBgCover&&effectivelySilent&&!v.__axUserEngaged)return true;
}
if(effectivelySilent){
if(!inFs&&!v.__axUserEngaged)return true;
if(!inRealP)return true;
if(v.loop&&(!isFinite(dur)||dur<=60))return true;
if(/(?:^|[\s_-])(hero|banner|background|bg-?vid|ambient|decorat|showcase|promo|feature-?vid|marquee|carousel|card-?vid|feed-?preview|inline-?preview|gif|sticker|emoji|avatar|hover|preview|thumb|thumbnail|teaser|spinner|loader|animation|motion|demo|mockup|illustration)(?:$|[\s_-])/.test(cid))return true;
if(v.closest&&v.closest('a[href],button,header,nav,footer')&&!inFs)return true;
}
return false;
}catch(e){return false;}
}
function isAudibleVid(v){
try{
if(!v||v.muted||v.volume<0.01)return false;
if(typeof v.webkitAudioDecodedByteCount==='number'&&v.currentTime>1.0&&v.webkitAudioDecodedByteCount===0)return false;
return true;
}catch(e){return false;}
}
function isElemVisible(v){
try{
if(!v||!v.isConnected)return false;
var el=v,steps=0;
while(el&&el.nodeType===1&&steps<8){
steps++;
var cs=getComputedStyle(el);
if(cs&&(cs.display==='none'||cs.visibility==='hidden'||parseFloat(cs.opacity)<0.08))return false;
el=el.parentElement;
}
return true;
}catch(e){return true;}
}
function isVideoOccludedByArtwork(v){
try{
if(!v||!v.isConnected)return false;
var r=v.getBoundingClientRect();
if(r.width<40||r.height<40)return false;
var cx=r.left+r.width*0.5,cy=r.top+r.height*0.5;
if(cx<0||cy<0||cx>=window.innerWidth||cy>=window.innerHeight||!document.elementFromPoint)return false;
var hit=document.elementFromPoint(cx,cy);
if(!hit||hit===v||(v.contains&&v.contains(hit)))return false;
var img=hit.tagName==='IMG'?hit:(hit.querySelector?hit.querySelector('img'):null);
if(!img||!(img.naturalWidth||0))return false;
var ics=getComputedStyle(img),ir=img.getBoundingClientRect();
return !!(ics&&ics.display!=='none'&&ics.visibility!=='hidden'&&parseFloat(ics.opacity||'1')>0.85&&ir.width>=r.width*0.55&&ir.height>=r.height*0.55);
}catch(e){return false;}
}
function isRealVideoEl(v){
try{
if(!v||v.tagName!=='VIDEO')return false;
if(isYoutubeBrowseFeed())return false;
if(!v.videoWidth||!v.videoHeight)return false;
if(isDecorativeVid(v))return false;
if(pipOn&&v===vid)return true;
if(!isElemVisible(v))return false;
if(isVideoOccludedByArtwork(v))return false;
var r=v.getBoundingClientRect();
if(r.width<160||r.height<90)return false;
if(area(v)<14400)return false;
var fsEl=document.fullscreenElement||document.webkitFullscreenElement;
var inFs=!!(fsEl&&(fsEl===v||(fsEl.contains&&fsEl.contains(v))));
if(!inFs&&!isAudibleVid(v)&&!v.__axUserEngaged)return false;
return true;
}catch(e){return false;}
}
window.__axIsRealPipVideo=isRealVideoEl;
window.__axIsYtBrowseFeed=isYoutubeBrowseFeed;
try{
if(!window.__axEngageHooked){
window.__axEngageHooked=true;
function markEngagedNear(t){
try{
if(!t||t.nodeType!==1)return;
if(t.tagName==='VIDEO'||t.tagName==='AUDIO'){t.__axUserEngaged=true;return;}
if(t.closest&&t.closest('a[href]')&&!t.closest('.ytp-chrome-bottom,.vjs-control-bar,.plyr__controls,.jw-controls,.art-bottom'))return;
var box=t.closest?t.closest('.html5-video-player,#movie_player,#shorts-player,.jwplayer,.video-js,video-js,.plyr,.artplayer-app,.dplayer,.xgplayer,.shaka-video-container,.clappr-player,[data-plyr],[data-testid*="videoplayer" i],[class*="video-player" i]'):null;
if(box&&box.querySelector){var v=box.querySelector('video');if(v&&!isYoutubeBrowseFeed())v.__axUserEngaged=true;}
}catch(e){}
}
document.addEventListener('pointerdown',function(e){markEngagedNear(e.target);},{capture:true,passive:true});
document.addEventListener('click',function(e){markEngagedNear(e.target);},{capture:true,passive:true});
document.addEventListener('volumechange',function(e){
var t=e.target;
if(t&&(t.tagName==='VIDEO'||t.tagName==='AUDIO')&&!t.muted&&t.volume>=0.01)t.__axUserEngaged=true;
},{capture:true,passive:true});
document.addEventListener('seeked',function(e){
var t=e.target;
if(t&&(t.tagName==='VIDEO'||t.tagName==='AUDIO'))t.__axUserEngaged=true;
},{capture:true,passive:true});
document.addEventListener('fullscreenchange',function(){
var fs=document.fullscreenElement||document.webkitFullscreenElement;
if(!fs)return;
if(fs.tagName==='VIDEO')fs.__axUserEngaged=true;
else if(fs.querySelector){var v=fs.querySelector('video');if(v)v.__axUserEngaged=true;}
},{capture:true,passive:true});
}
}catch(e){}
function playingVideo(){
if(isYoutubeBrowseFeed())return null;
var best=null,bestScore=0,vs=document.getElementsByTagName('video');
for(var i=0;i<vs.length;i++){
var v=vs[i];
if(v.paused||v.ended||v.readyState<2)continue;
if(!isRealVideoEl(v))continue;
var a=area(v);
var sc=a+(isAudibleVid(v)?5000000:0)+(v.__axUserEngaged?1000000:0);
if(sc>bestScore){best=v;bestScore=sc;}
}
return best;
}
function cur(){
if(vid&&vid.isConnected&&isRealVideoEl(vid))return vid;
return playingVideo()||(last&&last.isConnected&&isRealVideoEl(last)?last:null);
}
function isVidBuffering(v){
try{
if(!v||v.ended)return false;
var mp=ytp();
if(mp&&mp.getPlayerState){
var ps=mp.getPlayerState();
if(ps===3)return true;
}
if(!v.paused&&v.readyState<3)return true;
return false;
}catch(e){return false;}
}
function ownState(){
var v=null,s=0;
if(!isTop&&(innerWidth<200||innerHeight<110))return {s:0,w:0,h:0,a:false,d:0};
var now=Date.now();
var skipping=skipLoadUntil&&now<skipLoadUntil&&!userPaused;
var skipReadyAge=(now-skipAt)>=850;
if(pipOn&&vid&&vid.isConnected&&!frameMode){
v=vid;last=vid;
if(skipping){
var readyNow=!vid.paused&&!vid.ended&&vid.readyState>=3&&!isVidBuffering(vid);
if(readyNow&&(skipSawLoad||skipReadyAge||!skipBefore||didAdvance(skipBefore))){skipLoadUntil=0;s=1;}
else{if(vid.paused||vid.readyState<3||isVidBuffering(vid))skipSawLoad=true;s=3;}
}else if(vid.paused||vid.ended){s=2;}
else if(isVidBuffering(vid)){s=3;}
else{s=1;}
}else{
v=playingVideo();
if(v){
last=v;
if(isVidBuffering(v)){skipSawLoad=true;s=3;}
else if(skipping&&skipBefore&&!skipSawLoad&&!skipReadyAge&&!didAdvance(skipBefore)){s=3;}
else{if(skipping)skipLoadUntil=0;s=1;}
}else if(skipping&&pipOn){
skipSawLoad=true;
v=last&&last.isConnected?last:null;
s=3;
}else if(last&&last.isConnected&&last.paused&&!last.ended&&isRealVideoEl(last)){v=last;s=2;}
}
var vd=(v&&isFinite(v.duration)&&v.duration>0)?Math.round(v.duration):0;
return {s:s,w:v?v.videoWidth:0,h:v?v.videoHeight:0,a:!!(v&&isAudibleVid(v)),d:vd};
}
function report(){
try{
var o=ownState(),s=o.s,w=o.w,h=o.h,a=!!o.a,d=o.d||0;
if(frameMode&&pipOn){
var kr=kidState(true);
if(kr){s=kr.s;w=kr.w;h=kr.h;a=!!kr.a;d=kr.d||0;}else{s=1;a=true;}
}else if(s!==1){
var kb=kidState(false);
if(kb&&(kb.s===1||s===0)){s=kb.s;w=kb.w;h=kb.h;a=!!kb.a;d=kb.d||0;}
}
var k=s+':'+(a?1:0)+':'+(h?Math.round(w/h*40):0)+':'+(d>0?(d<5?1:2):0);
if(k!==sig||!isTop){sig=k;emit(s,w,h,a,d);}
}catch(e){}
}
function block(e){if(pipOn||audioPipOn){e.stopImmediatePropagation();}}
document.addEventListener('visibilitychange',block,true);
window.addEventListener('pagehide',block,true);
window.addEventListener('blur',block,true);
var allow=false,allowUntil=0;
function open_(){return allow||Date.now()<allowUntil;}
function trackMediaEl(el){
try{
if(!el||el.__lqTracked)return;
el.__lqTracked=true;
if(mediaEls.length>=16){
var kept=[];
for(var i=0;i<mediaEls.length;i++){var m=mediaEls[i];if(m&&(!m.paused||m.isConnected))kept.push(m);}
mediaEls=kept.slice(-12);
}
mediaEls.push(el);
['play','playing','pause','ended','emptied','waiting','stalled','canplay','loadstart','loadeddata','timeupdate'].forEach(function(ev){
el.addEventListener(ev,function(){
if(ev==='timeupdate'){
if(skipLoadUntil&&el.readyState>=3&&!el.paused&&!el.ended&&(skipSawLoad||Date.now()-skipAt>=650||didAdvance(skipBefore))){
skipLoadUntil=0;
report();reportAudio(true);
}
return;
}
if(ev==='play'||ev==='playing'||ev==='canplay'||ev==='loadeddata'){
if(!isRealVideoEl(el)){lastAudio=el;audioUserPaused=false;}
if(ev==='playing'&&el.readyState>=3&&skipLoadUntil&&(skipSawLoad||Date.now()-skipAt>=500||!skipBefore||didAdvance(skipBefore))){skipLoadUntil=0;}
setTimeout(function(){report();reportAudio(true);},35);
}else if(ev==='waiting'||ev==='stalled'||ev==='loadstart'){
if(skipLoadUntil)skipSawLoad=true;
setTimeout(function(){report();reportAudio(true);},35);
}else{
if(ev==='emptied'&&skipLoadUntil)skipSawLoad=true;
setTimeout(function(){report();reportAudio();},120);
}
},false);
});
}catch(e){}
}
function onMetaPoke(){
try{
setTimeout(function(){reportAudio(true);},30);
setTimeout(function(){reportAudio(true);},320);
setTimeout(function(){reportAudio(true);},950);
}catch(e){}
}
try{
if(navigator.mediaSession&&!navigator.mediaSession.__lqHooked){
var msProto=Object.getPrototypeOf(navigator.mediaSession);
if(msProto&&typeof msProto.setActionHandler==='function'&&!msProto.setActionHandler.__lqHooked){
var pSah=msProto.setActionHandler;
var wSah=function(act,fn){
try{if(typeof fn==='function')msHandlers[act]=fn;else if(fn===null&&act!=='nexttrack'&&act!=='previoustrack')delete msHandlers[act];}catch(e){}
try{setTimeout(reportAudio,80);}catch(e){}
return pSah.apply(this,arguments);
};
wSah.__lqHooked=true;
try{msProto.setActionHandler=wSah;}catch(e){
var oSah=navigator.mediaSession.setActionHandler.bind(navigator.mediaSession);
navigator.mediaSession.setActionHandler=function(act,fn){
try{if(typeof fn==='function')msHandlers[act]=fn;else if(fn===null&&act!=='nexttrack'&&act!=='previoustrack')delete msHandlers[act];}catch(e){}
try{setTimeout(reportAudio,80);}catch(e){}
return oSah(act,fn);
};
}
}
try{
if(typeof window.MediaMetadata==='function'&&!window.MediaMetadata.__lqWrapped){
var OrigMM=window.MediaMetadata;
var WrappedMM=function(init){
if(init&&typeof init==='object'){
lastCreatedMeta={
title:(init.title||'').trim(),
artist:(init.artist||init.album||'').trim(),
artwork:Array.isArray(init.artwork)?init.artwork.slice():[]
};
lastCreatedMetaAt=Date.now();
onMetaPoke();
}
return new OrigMM(init);
};
WrappedMM.prototype=OrigMM.prototype;
WrappedMM.__lqWrapped=true;
window.MediaMetadata=WrappedMM;
}
}catch(e){}
try{
var mdDesc=msProto&&Object.getOwnPropertyDescriptor(msProto,'metadata');
if(mdDesc&&mdDesc.set&&mdDesc.configurable){
Object.defineProperty(msProto,'metadata',{
configurable:true,enumerable:mdDesc.enumerable,
get:function(){return mdDesc.get?mdDesc.get.call(this):undefined;},
set:function(v){
if(v&&typeof v==='object'){
lastCreatedMeta={
title:(v.title||'').trim(),
artist:(v.artist||v.album||'').trim(),
artwork:v.artwork?Array.prototype.slice.call(v.artwork):[]
};
lastCreatedMetaAt=Date.now();
}
var r=mdDesc.set.call(this,v);
onMetaPoke();
return r;
}
});
}
}catch(e){}
navigator.mediaSession.__lqHooked=true;
}
}catch(e){}
try{
var td=Object.getOwnPropertyDescriptor(Document.prototype,'title');
if(td&&td.set&&td.configurable&&!Document.prototype.__lqTitHooked){
Document.prototype.__lqTitHooked=true;
Object.defineProperty(Document.prototype,'title',{
configurable:true,enumerable:td.enumerable,
get:function(){return td.get?td.get.call(this):'';},
set:function(v){
var prev=td.get?td.get.call(this):'';
var r=td.set.call(this,v);
if(v!==prev&&(audioPipOn||pipOn||lastAudio||mediaEls.length>0||document.getElementsByTagName('audio').length>0)){onMetaPoke();}
return r;
}
});
}
}catch(e){}
var spDomObs=null,spObsBound=false;
function bindMetaObservers(){
try{
if(typeof MutationObserver==='undefined')return;
if(!spObsBound){
var titEl=document.querySelector('title');
if(titEl){
new MutationObserver(function(){
if(audioPipOn||pipOn||lastAudio||mediaEls.length>0||document.getElementsByTagName('audio').length>0)onMetaPoke();
}).observe(titEl,{childList:true,characterData:true,subtree:true});
spObsBound=true;
}
}
if(location.hostname.toLowerCase().indexOf('spotify.com')>=0&&!spDomObs){
var bar=document.querySelector('[data-testid="now-playing-widget"],[data-testid="now-playing-bar"],footer');
if(bar){
var mT=0;
spDomObs=new MutationObserver(function(){
if(mT)return;
mT=setTimeout(function(){mT=0;reportAudio(true);},120);
});
spDomObs.observe(bar,{childList:true,characterData:true,subtree:true,attributes:true,attributeFilter:['src','srcset','aria-label','href']});
}
}
}catch(e){}
}
if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',bindMetaObservers,{once:true});}
else{bindMetaObservers();}
setTimeout(bindMetaObservers,1500);
setTimeout(bindMetaObservers,4000);
try{
if(isTop&&(location.hostname||'').toLowerCase().indexOf('spotify.com')>=0&&!window.__lqSpNetHook){
window.__lqSpNetHook=1;
function spImgFromMeta(u){
if(!u)return '';
var s=String(u).trim();
if(s.indexOf('spotify:image:')===0)return 'https://i.scdn.co/image/'+s.slice(14);
if(s.indexOf('//')===0)return 'https:'+s;
if(s.indexOf('http')===0)return s;
return '';
}
function spExtractTrackObj(obj,depth){
if(!obj||typeof obj!=='object'||depth>6)return null;
try{
var tr=obj.track||obj.current_track||obj.item;
if(tr&&typeof tr==='object'){
var m=tr.metadata;
if(m&&typeof m==='object'){
if(m.is_advertisement==='true'||m.is_advertisement===true)return null;
var t=(m.title||m.track_title||tr.name||'').trim();
if(t){
var ars=[];
if(m.artist_name)ars.push(String(m.artist_name).trim());
for(var ai=1;ai<=3;ai++){if(m['artist_name:'+ai])ars.push(String(m['artist_name:'+ai]).trim());}
var ar=ars.filter(Boolean).join(', ')||(m.album_title||'').trim();
var art=spImgFromMeta(m.image_xlarge_url||m.image_large_url||m.image_url||m.image_small_url||'');
return {t:t,ar:ar,art:art};
}
}
if(tr.name&&typeof tr.name==='string'){
var ar2='';
if(Array.isArray(tr.artists)){
ar2=tr.artists.map(function(a){return a&&a.name?String(a.name).trim():'';}).filter(Boolean).join(', ');
}
var art2='';
if(tr.album&&Array.isArray(tr.album.images)&&tr.album.images.length){
art2=spImgFromMeta(tr.album.images[0].url||'');
}
return {t:tr.name.trim(),ar:ar2,art:art2};
}
}
var keys=['player_state','state','cluster','track_window','playback_state','update'];
for(var k=0;k<keys.length;k++){
if(obj[keys[k]]&&typeof obj[keys[k]]==='object'){
var hit=spExtractTrackObj(obj[keys[k]],depth+1);
if(hit)return hit;
}
}
if(Array.isArray(obj.payloads)){
for(var p=0;p<obj.payloads.length;p++){
var pl=obj.payloads[p];
if(typeof pl==='string'&&pl.charAt(0)==='{'){try{pl=JSON.parse(pl);}catch(e){pl=null;}}
if(pl&&typeof pl==='object'){
var ph=spExtractTrackObj(pl,depth+1);
if(ph)return ph;
}
}
}
}catch(e){}
return null;
}
function spConsumeText(txt){
if(!txt||typeof txt!=='string'||txt.length<24||txt.length>450000)return;
if(txt.indexOf('artist_name')<0&&txt.indexOf('image_url')<0&&txt.indexOf('player_state')<0&&txt.indexOf('current_track')<0)return;
try{
var j=JSON.parse(txt);
var res=spExtractTrackObj(j,0);
if(res&&res.t){
var changed=(res.t!==spNetT)||(res.ar&&res.ar!==spNetAr)||(res.art&&res.art!==spNetArt);
if(changed){
spNetT=res.t;
if(res.ar)spNetAr=res.ar;
if(res.art)spNetArt=res.art;
spNetAt=Date.now();
if(skipLoadUntil)skipLoadUntil=0;
reportAudio(true);
setTimeout(function(){reportAudio(true);},220);
}
}
}catch(e){}
}
var SP_NET_RE=/spotify\.com\/.*(connect-state|track-playback|me\/player|melody|state)/i;
if(typeof window.WebSocket==='function'&&!window.WebSocket.__lqSp){
var OrigWS=window.WebSocket;
var WrappedWS=function(url,protocols){
var ws=(arguments.length>1)?new OrigWS(url,protocols):new OrigWS(url);
try{
if(typeof url==='string'&&url.indexOf('spotify.com')>=0){
ws.addEventListener('message',function(ev){
try{if(typeof ev.data==='string')spConsumeText(ev.data);}catch(e){}
},false);
}
}catch(e){}
return ws;
};
WrappedWS.prototype=OrigWS.prototype;
WrappedWS.CONNECTING=OrigWS.CONNECTING;
WrappedWS.OPEN=OrigWS.OPEN;
WrappedWS.CLOSING=OrigWS.CLOSING;
WrappedWS.CLOSED=OrigWS.CLOSED;
WrappedWS.__lqSp=true;
window.WebSocket=WrappedWS;
}
if(typeof window.fetch==='function'&&!window.fetch.__lqSp){
var spOrigF=window.fetch;
var spWrapF=function(input,init){
try{
var u=(typeof input==='string')?input:(input&&typeof input.url==='string'?input.url:'');
if(u&&SP_NET_RE.test(u)){
if(init&&typeof init.body==='string')spConsumeText(init.body);
var pr=spOrigF.apply(this,arguments);
if(pr&&pr.then){
pr.then(function(resp){
try{if(resp&&resp.clone)resp.clone().text().then(spConsumeText).catch(function(){});}catch(e){}
}).catch(function(){});
}
return pr;
}
}catch(e){}
return spOrigF.apply(this,arguments);
};
spWrapF.__lqSp=true;
window.fetch=spWrapF;
}
if(window.XMLHttpRequest&&XMLHttpRequest.prototype&&!XMLHttpRequest.prototype.__lqSp){
var sxO=XMLHttpRequest.prototype.open,sxS=XMLHttpRequest.prototype.send;
XMLHttpRequest.prototype.open=function(m,u){this.__lqSpU=typeof u==='string'?u:'';return sxO.apply(this,arguments);};
XMLHttpRequest.prototype.send=function(body){
try{
if(this.__lqSpU&&SP_NET_RE.test(this.__lqSpU)){
if(typeof body==='string')spConsumeText(body);
this.addEventListener('load',function(){try{if(typeof this.responseText==='string')spConsumeText(this.responseText);}catch(e){}},false);
}
}catch(e){}
return sxS.apply(this,arguments);
};
XMLHttpRequest.prototype.__lqSp=true;
}
}
}catch(e){}
try{
var MP=HTMLMediaElement.prototype,oPause=MP.pause,oPlay=MP.play;
MP.pause=function(){
var userTapNow=(Date.now()-(window.__aurexLastTapAt||0))<1500||!!window.__aurexExplicitUserPause;
if(!userTapNow){
if(pipOn&&this===vid&&!allow)return;
if(audioPipOn&&(this===lastAudio||this.tagName==='AUDIO')&&!allow&&!audioUserPaused)return;
if(retUntil&&this===retVid&&Date.now()<retUntil&&!allow)return;
}else{
if(window.__aurexExplicitUserPause){userPaused=true;audioUserPaused=true;}
retUntil=0;retPlay=false;pipTransUntil=0;window.__aurexBgTransitionUntil=0;
if(syncIv){clearInterval(syncIv);syncIv=0;}
}
return oPause.apply(this,arguments);
};
MP.play=function(){
trackMediaEl(this);
var explicitPlay=!!window.__aurexExplicitUserPlay;
var userTapPlay=(Date.now()-(window.__aurexLastTapAt||0))<1500;
if(explicitPlay){userPaused=false;audioUserPaused=false;hold=false;holdVid=null;window.__aurexExplicitPauseUntil=0;}
if(!explicitPlay&&!userTapPlay&&window.__aurexExplicitPauseUntil&&Date.now()<window.__aurexExplicitPauseUntil){return Promise.resolve();}
if(!explicitPlay){
if(hold&&this===holdVid&&!open_())return Promise.resolve();
if(pipOn&&this===vid&&userPaused&&!open_())return Promise.resolve();
if(audioPipOn&&(this===lastAudio||this.tagName==='AUDIO')&&audioUserPaused&&!open_())return Promise.resolve();
}
return oPlay.apply(this,arguments);
};
}catch(e){}
try{
var blockFs=function(proto,names){
names.forEach(function(n){
var o=proto[n];if(typeof o!=='function')return;
proto[n]=function(){
if(pipOn){try{return Promise.resolve();}catch(e){return undefined;}}
try{
var useAx=window.__axUseAurexPlayer!==false&&window.AurexMedia&&window.AurexMedia.fullscreen&&(!window.AurexMedia.useAurexPlayer||window.AurexMedia.useAurexPlayer());
if(isTop&&!hold&&useAx){
var el=this;
var pv=(el&&el.tagName==='VIDEO')?el:(el&&el.querySelector?el.querySelector('video'):null);
if(!pv&&el&&el.nodeType===1){var dv=findVideosDeep(el,0);if(dv.length)pv=dv[0];}
if(!pv){
var plv=playingVideo();
if(plv&&(el===plv||(el&&el.contains&&el.contains(plv))||(plv.contains&&plv.contains(el))))pv=plv;
}
if(pv){
pv.__axUserEngaged=true;
var ok=false;try{ok=!!enter(true,true);}catch(_){}
if(ok){window.AurexMedia.fullscreen();return Promise.resolve();}
}else{
var kf=pickKid(null,true);
var hasKid=!!(kf&&kf.el&&(el===kf.el||(el&&el.contains&&el.contains(kf.el))));
var ifr=(el&&el.tagName==='IFRAME')?el:(el&&el.querySelector?el.querySelector('iframe[allowfullscreen],iframe'):null);
var isVidIfr=!!(ifr&&area(ifr)>=24000&&(ifr.hasAttribute('allowfullscreen')||ifr.allowFullscreen));
if(hasKid||isVidIfr){
var ok2=false;try{ok2=!!enter(true,true);}catch(_){}
if(ok2){window.AurexMedia.fullscreen();return Promise.resolve();}
}
}
}
}catch(e){}
return o.apply(this,arguments);
};
});
};
blockFs(Element.prototype,['requestFullscreen','webkitRequestFullscreen','webkitRequestFullScreen','mozRequestFullScreen','msRequestFullscreen']);
blockFs(HTMLVideoElement.prototype,['webkitEnterFullscreen','webkitEnterFullScreen']);
if(screen&&screen.orientation&&typeof screen.orientation.lock==='function'){
var oLock=screen.orientation.lock.bind(screen.orientation);
screen.orientation.lock=function(o){
if(!(document.fullscreenElement||document.webkitFullscreenElement)){try{return Promise.resolve();}catch(e){return undefined;}}
return oLock(o);
};
}
}catch(e){}
document.addEventListener('timeupdate',function(e){var t=e.target;if(t&&t.tagName==='VIDEO'&&!t.paused)lastPlayAt=Date.now();},true);
function endRetGuard(){window.__aurexLastTapAt=Date.now();retUntil=0;retPlay=false;pipTransUntil=0;window.__aurexBgTransitionUntil=0;if(syncIv){clearInterval(syncIv);syncIv=0;}}
['pointerdown','touchstart','click','keydown'].forEach(function(ev){document.addEventListener(ev,endRetGuard,{capture:true,passive:true});});
document.addEventListener('touchstart',function(){hold=false;holdVid=null;},{capture:true,passive:true});
function doPlay(v){allow=true;try{var p=oPlayCall(v);if(p&&p.catch)p.catch(function(){});}catch(e){}allow=false;}
function oPlayCall(v){return HTMLMediaElement.prototype.play.call(v);}
function doPause(v){allow=true;try{v.pause();}catch(e){}allow=false;}
function armTransition(ms){
if(fwd('armTransition',[ms]))return;
var d=ms||4800;
pipTransUntil=Math.max(pipTransUntil,Date.now()+d);
userPaused=false;
window.__aurexExplicitUserPause=false;
window.__aurexBgWasPlaying=true;
window.__aurexBgTransitionStart=Date.now();
window.__aurexBgTransitionUntil=Math.max(window.__aurexBgTransitionUntil||0,Date.now()+d);
}
function onNativePause(){
if(!pipOn||allow)return;
if(pipTransUntil&&Date.now()<pipTransUntil&&vid&&vid.paused&&!vid.ended&&!window.__aurexExplicitUserPause){
userPaused=false;
var mp=ytp();
allow=true;try{if(mp&&mp.playVideo)mp.playVideo();}catch(e){}allow=false;
doPlay(vid);
setTimeout(function(){
if(pipOn&&vid&&vid.paused&&!vid.ended&&!userPaused&&!window.__aurexExplicitUserPause){
var mp2=ytp();
allow=true;try{if(mp2&&mp2.playVideo)mp2.playVideo();}catch(e){}allow=false;
doPlay(vid);
}
},120);
return;
}
if(vid&&vid.paused&&!vid.ended)userPaused=true;
setTimeout(report,120);
}
function onNativePlay(){if(pipOn){userPaused=false;setTimeout(report,120);}}
var impEls=[],wdObs=null,wdRaf=0,wdIv=0,wdCount=0,wdT0=0;
function imp(el,prop,val){
try{
var sv=el.__lqSv;
if(!sv){sv=el.__lqSv={};impEls.push(el);}
if(!(prop in sv))sv[prop]=[el.style.getPropertyValue(prop),el.style.getPropertyPriority(prop)];
if(el.style.getPropertyValue(prop)!==val||el.style.getPropertyPriority(prop)!=='important')el.style.setProperty(prop,val,'important');
}catch(e){}
}
function restoreImp(){
for(var i=0;i<impEls.length;i++){
var el=impEls[i],sv=el.__lqSv;if(!sv)continue;
try{for(var p in sv){var o=sv[p];if(o[0])el.style.setProperty(p,o[0],o[1]);else el.style.removeProperty(p);}}catch(e){}
try{delete el.__lqSv;}catch(e){el.__lqSv=null;}
}
impEls=[];
}
var ANC_STY=[['transform','none'],['translate','none'],['scale','none'],['rotate','none'],['filter','none'],['perspective','none'],
['contain','none'],['container-type','normal'],['clip-path','none'],['mask','none'],['backdrop-filter','none'],['will-change','auto'],
['overflow','visible'],['opacity','1'],['transition','none'],['animation','none'],['content-visibility','visible']];
function applyLayout(){
var v=vid;if(!v||!v.isConnected)return;
if(innerWidth!==lastW||innerHeight!==lastH){offX=0;offY=0;lastW=innerWidth;lastH=innerHeight;}
var oz=(offX||offY)?true:false;
var ft=computeFitTransform(v,fitMode,zoomV);
var vs=[['position','fixed'],['left',offX+'px'],['top',offY+'px'],['right',oz?'auto':'0'],['bottom',oz?'auto':'0'],['width','100vw'],['height','100vh'],
['min-width','0'],['min-height','0'],['max-width','none'],['max-height','none'],['margin','0'],['padding','0'],['border','0'],['outline','0'],['box-sizing','border-box'],
['transform',ft],['transform-origin','center center'],['object-fit','contain'],['background','#000'],['z-index','2147483646'],
['opacity','1'],['visibility','visible'],['display','block'],['pointer-events','none'],['animation','none'],
['filter','none'],['translate','none'],['scale','none'],['rotate','none']];
var i,j;
for(i=0;i<vs.length;i++)imp(v,vs[i][0],vs[i][1]);
if(!fitAnimActive)imp(v,'transition','none');
"""
private val PIP_JS_P2 = """for(i=0;i<marked.length;i++)for(j=0;j<ANC_STY.length;j++)imp(marked[i],ANC_STY[j][0],ANC_STY[j][1]);
hideSiblings();
compensate();
}
function hideSiblings(){
try{
var c=vid;
while(c&&c.parentNode&&c!==document.body&&c!==document.documentElement){
var p=c.parentNode;
if(p.children){
for(var si=0;si<p.children.length;si++){
var ch=p.children[si];
if(ch===c||ch.nodeType!==1||ch.id==='__lqQVeil')continue;
var tn=ch.tagName;
if(tn==='STYLE'||tn==='SCRIPT'||tn==='LINK')continue;
imp(ch,'display','none');imp(ch,'visibility','hidden');imp(ch,'opacity','0');imp(ch,'pointer-events','none');
}
}
c=p.host||p;
}
}catch(e){}
}
var offX=0,offY=0,lastW=0,lastH=0;
function compensate(){
try{
var v=vid;if(!v||!v.isConnected)return;
if(!(innerWidth>0)||!(innerHeight>0))return;
for(var k=0;k<3;k++){
var r=v.getBoundingClientRect();
if(!(r.width>0)||!(r.height>0))return;
var dx=(r.left+r.width/2)-innerWidth/2,dy=(r.top+r.height/2)-innerHeight/2;
if(Math.abs(dx)<=1&&Math.abs(dy)<=1)return;
var prevErr=Math.abs(dx)+Math.abs(dy);
var nx=offX-dx,ny=offY-dy;
imp(v,'left',nx+'px');imp(v,'top',ny+'px');imp(v,'right','auto');imp(v,'bottom','auto');
var r2=v.getBoundingClientRect();
var dx2=(r2.left+r2.width/2)-innerWidth/2,dy2=(r2.top+r2.height/2)-innerHeight/2;
if(Math.abs(dx2)+Math.abs(dy2)<prevErr){
offX=nx;offY=ny;
}else{
offX=0;offY=0;
imp(v,'left','0');imp(v,'top','0');imp(v,'right','0');imp(v,'bottom','0');
return;
}
}
}catch(e){}
}
function layoutOk(){
try{
var v=vid;if(!v||!v.isConnected)return true;
if(!st||!st.isConnected||!v.hasAttribute(ATTR))return false;
var cs=getComputedStyle(v);
if(cs.position!=='fixed'||cs.visibility!=='visible'||cs.display==='none'||cs.transitionDuration.replace(/[0s,\s]/g,'')!=='')return false;
var W=innerWidth,H=innerHeight;
if(Math.abs(parseFloat(cs.width)-W)>1.5||Math.abs(parseFloat(cs.height)-H)>1.5)return false;
if(zoomV===1){var r=v.getBoundingClientRect();if(Math.abs(r.left)>1.5||Math.abs(r.top)>1.5||Math.abs(r.width-W)>1.5||Math.abs(r.height-H)>1.5)return false;}
return true;
}catch(e){return true;}
}
function retarget(nv){
try{
if(vid){try{vid.removeEventListener('pause',onNativePause);vid.removeEventListener('play',onNativePlay);}catch(e){}}
var n=document.querySelectorAll('['+ATTR+'],['+ANC+']');
for(var i=0;i<n.length;i++){n[i].removeAttribute(ATTR);n[i].removeAttribute(ANC);}
for(var j=0;j<marked.length;j++){try{marked[j].removeAttribute(ANC);marked[j].removeAttribute(ATTR);}catch(e){}}
marked=[];restoreImp();stopWatchdog();
vid=nv;last=nv;offX=0;offY=0;userPaused=nv.paused&&!nv.ended;
vid.addEventListener('pause',onNativePause);vid.addEventListener('play',onNativePlay);
vid.setAttribute(ATTR,'1');
for(var el=vid.parentNode;el;el=el.parentNode||el.host){
if(el.nodeType===1){if(el===document.documentElement)break;el.setAttribute(ANC,'1');marked.push(el);}
}
applyLayout();startWatchdog();
setTimeout(report,60);
}catch(e){}
}
function enforce(){
if(!pipOn)return;
if(!frameMode&&(!vid||!vid.isConnected||(vid.paused&&!vid.ended&&!userPaused))){
var nv=playingVideo();
if(nv&&nv!==vid){retarget(nv);return;}
}
if(!vid||!vid.isConnected)return;
if(st&&!st.isConnected){try{(document.head||document.documentElement).appendChild(st);}catch(e){}}
if(!vid.hasAttribute(ATTR)){
try{
vid.setAttribute(ATTR,'1');
for(var el=vid.parentNode;el;el=el.parentNode||el.host){
if(el.nodeType===1){if(el===document.documentElement)break;if(!el.hasAttribute(ANC)){el.setAttribute(ANC,'1');marked.push(el);}}
}
hideSiblings();
}catch(e){}
}
if(layoutOk())return;
var now=Date.now();
if(now-wdT0>1000){wdT0=now;wdCount=0;}
if(++wdCount>120)return;
applyLayout();
}
function schedEnforce(){
if(wdRaf||!pipOn)return;
try{wdRaf=requestAnimationFrame(function(){wdRaf=0;enforce();});}catch(e){wdRaf=0;enforce();}
}
var vfLastAt=0,vfLastT=-1,vfLastF=-1,vfRevAt=0,vfCbId=0,vfVid=null;
function hookVfc(v){
try{
if(!v||frameMode||typeof v.requestVideoFrameCallback!=='function')return;
if(vfVid===v&&vfCbId)return;
vfVid=v;vfLastAt=Date.now();
var onF=function(){
vfCbId=0;
if(!pipOn||vid!==v)return;
vfLastAt=Date.now();
try{vfCbId=v.requestVideoFrameCallback(onF);}catch(e){}
};
vfCbId=v.requestVideoFrameCallback(onF);
}catch(e){}
}
function checkFrozenFrame(){
try{
if(!pipOn||frameMode)return;
var v=cur();
if(!v||v.paused||v.ended||v.readyState<3||isAd(ytp())){vfLastT=-1;vfLastF=-1;return;}
hookVfc(v);
var now=Date.now(),ct=v.currentTime||0,fc=frames(v);
if(vfLastT<0){vfLastT=ct;vfLastF=fc;if(!vfLastAt)vfLastAt=now;return;}
var dt=ct-vfLastT;
if(dt>=0.75){
var hasVfc=typeof v.requestVideoFrameCallback==='function';
var stalled=hasVfc?(now-vfLastAt>=1150):(fc>=0&&fc===vfLastF);
vfLastT=ct;vfLastF=fc;
if(stalled&&(now-vfRevAt>2400)){
vfRevAt=now;
revive(true);
}
}else if(dt<-0.2){vfLastT=ct;vfLastF=fc;}
}catch(e){}
}
var wdResizeObs=null;
function schedDoubleRafLayout(){
try{requestAnimationFrame(function(){if(!pipOn)return;offX=0;offY=0;lastW=0;lastH=0;applyLayout();requestAnimationFrame(function(){if(!pipOn)return;offX=0;offY=0;lastW=0;lastH=0;applyLayout();});});}catch(e){if(pipOn)applyLayout();}
}
function onLayoutEvent(){
offX=0;offY=0;lastW=0;lastH=0;
schedEnforce();
schedDoubleRafLayout();
}
function startWatchdog(){
stopWatchdog();
vfLastAt=Date.now();vfLastT=-1;vfLastF=-1;
try{
wdObs=new MutationObserver(function(ms){
var hasChild=false;
for(var mi=0;mi<ms.length;mi++){if(ms[mi].type==='childList'){hasChild=true;break;}}
if(hasChild)hideSiblings();
enforce();
});
var cfg={attributes:true,attributeFilter:['style','class','hidden','width','height']};
var ancCfg={attributes:true,attributeFilter:['style','class','hidden','width','height'],childList:true};
wdObs.observe(vid,cfg);
for(var i=0;i<marked.length;i++)wdObs.observe(marked[i],ancCfg);
}catch(e){wdObs=null;}
try{
if(typeof ResizeObserver==='function'){
wdResizeObs=new ResizeObserver(function(){if(pipOn)onLayoutEvent();});
if(document.documentElement)wdResizeObs.observe(document.documentElement);
if(vid)wdResizeObs.observe(vid);
}
}catch(e){wdResizeObs=null;}
if(vid&&!frameMode)hookVfc(vid);
window.addEventListener('resize',onLayoutEvent,true);
window.addEventListener('orientationchange',onLayoutEvent,true);
try{if(window.visualViewport)window.visualViewport.addEventListener('resize',onLayoutEvent);}catch(e){}
wdIv=setInterval(function(){schedEnforce();checkFrozenFrame();},800);
}
function stopWatchdog(){
try{if(wdObs)wdObs.disconnect();}catch(e){}
wdObs=null;
try{if(wdResizeObs)wdResizeObs.disconnect();}catch(e){}
wdResizeObs=null;
try{if(vfVid&&vfCbId&&vfVid.cancelVideoFrameCallback)vfVid.cancelVideoFrameCallback(vfCbId);}catch(e){}
vfCbId=0;vfVid=null;vfLastT=-1;vfLastF=-1;
window.removeEventListener('resize',onLayoutEvent,true);
window.removeEventListener('orientationchange',onLayoutEvent,true);
try{if(window.visualViewport)window.visualViewport.removeEventListener('resize',onLayoutEvent);}catch(e){}
if(wdIv){clearInterval(wdIv);wdIv=0;}
if(wdRaf){try{cancelAnimationFrame(wdRaf);}catch(e){}wdRaf=0;}
}
function enter(autoPlay,forceFs){
if(pipOn&&vid&&vid.isConnected){
if(st&&!st.isConnected){try{(document.head||document.documentElement).appendChild(st);}catch(e){}}
offX=0;offY=0;lastW=0;lastH=0;
applyLayout();
schedDoubleRafLayout();
if(autoPlay&&!frameMode){userPaused=false;if(vid.paused&&!vid.ended)doPlay(vid);}
return true;
}
if(!forceFs&&isYoutubeBrowseFeed())return false;
var pv=playingVideo(),kf=pickKid(pv,false);
var v=kf?kf.el:(pv||null);
if(!v){
var vs=forceFs?findVideosDeep(document,0):Array.prototype.slice.call(document.getElementsByTagName('video'));
if(!vs.length&&!forceFs)vs=findVideosDeep(document,0);
var bestScore=-1;
for(var i=0;i<vs.length;i++){
var cand=vs[i];
if(!cand||!cand.isConnected)continue;
var hasSrc=!!(cand.currentSrc||cand.src||cand.videoWidth>0||cand.readyState>=1);
if(!hasSrc)continue;
var a=area(cand);
if(forceFs){
if(!isElemVisible(cand))continue;
if(a<4800&&cand.videoWidth<120)continue;
}else{
if(!isRealVideoEl(cand))continue;
}
var sc=a+(isAudibleVid(cand)?3000000:0)+(!cand.paused&&!cand.ended?1000000:0)+((isFinite(cand.duration)&&cand.duration>10)?400000:0)+(cand.videoWidth>=240?200000:0);
if(sc>bestScore){bestScore=sc;v=cand;}
}
if(v&&forceFs)v.__axUserEngaged=true;
}
if(!v&&last&&last.isConnected&&(forceFs||isRealVideoEl(last)))v=last;
if(!v){kf=pickKid(null,true);if(kf)v=kf.el;}
if(!v&&forceFs){
var fsEl=document.fullscreenElement||document.webkitFullscreenElement;
var ifrs=document.getElementsByTagName('iframe'),bestIfr=null,bestIA=-1;
for(var ii=0;ii<ifrs.length;ii++){
var fr=ifrs[ii];
if(!fr||!fr.isConnected||!isElemVisible(fr))continue;
var ia=area(fr);
if(ia<24000&&fr!==fsEl)continue;
if(fr!==fsEl&&!fr.hasAttribute('allowfullscreen')&&!fr.allowFullscreen)continue;
if(ia>bestIA){bestIA=ia;bestIfr=fr;}
}
if(bestIfr&&bestIfr.contentWindow){kf={k:{win:bestIfr.contentWindow},el:bestIfr};v=bestIfr;}
}
if(!v)return false;
frameMode=!!kf;kidRoute=kf?kf.k.win:null;
var loading=!frameMode&&v.readyState<3&&!v.ended;
var hiccup=!frameMode&&v.paused&&!v.ended&&(autoPlay||loading||(lastPlayAt>0&&Date.now()-lastPlayAt<1500));
vid=v;pipOn=true;window.__lqPipOn=true;try{if(window.__aurexDark&&window.__aurexDark.syncPip)window.__aurexDark.syncPip(true);}catch(ed){}userPaused=(frameMode||hiccup||autoPlay)?false:(v.paused&&!v.ended);offX=0;offY=0;
try{
Object.defineProperty(document,'hidden',{configurable:true,get:function(){return false;}});
Object.defineProperty(document,'visibilityState',{configurable:true,get:function(){return 'visible';}});
}catch(e){}
if(!frameMode){
vid.addEventListener('pause',onNativePause);vid.addEventListener('play',onNativePlay);
try{
if(!('__lqOldPoster' in vid))vid.__lqOldPoster=vid.hasAttribute('poster')?vid.getAttribute('poster'):null;
vid.removeAttribute('poster');
}catch(e){}
}
st=document.createElement('style');st.id='__lqPipStyle';
st.textContent='html,body{overflow:hidden!important;background:#000!important;filter:none!important;-webkit-filter:none!important;backdrop-filter:none!important}'
+'html>*:not(body):not(head){display:none!important}'
+'body *:not(['+ATTR+']):not(['+ANC+']){visibility:hidden!important;opacity:0!important;pointer-events:none!important}body *::before,body *::after{visibility:hidden!important}'
+'['+ANC+']{transform:none!important;filter:none!important;perspective:none!important;contain:none!important;content-visibility:visible!important;clip-path:none!important;backdrop-filter:none!important;will-change:auto!important;overflow:visible!important;opacity:1!important;background:none!important;border:0!important;box-shadow:none!important}'
+'html body video['+ATTR+'],html body iframe['+ATTR+']{visibility:visible!important;display:block!important;position:fixed!important;left:0!important;top:0!important;right:0!important;bottom:0!important;width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;margin:0!important;padding:0!important;transform:none!important;object-fit:contain!important;background:#000!important;z-index:2147483647!important;opacity:1!important;pointer-events:none!important;filter:none!important;-webkit-filter:none!important;will-change:auto!important}'
+'html,body{overscroll-behavior:none!important;touch-action:none!important;scroll-behavior:auto!important}'
+'body *,body *::before,body *::after{transition:none!important;animation:none!important}'
+'video['+ATTR+']::-webkit-media-controls,video['+ATTR+']::-webkit-media-controls-panel,video['+ATTR+']::-webkit-media-controls-enclosure,video['+ATTR+']::-webkit-media-controls-overlay-play-button,video['+ATTR+']::-webkit-media-controls-start-playback-button,video['+ATTR+']::cue{display:none!important;opacity:0!important;-webkit-appearance:none!important}';
(document.head||document.documentElement).appendChild(st);
vid.setAttribute(ATTR,'1');
for(var el=vid.parentNode;el;el=el.parentNode||el.host){
if(el.nodeType===1){if(el===document.documentElement)break;el.setAttribute(ANC,'1');marked.push(el);}
}
applyLayout();
startWatchdog();
schedDoubleRafLayout();
try{window.dispatchEvent(new Event('resize'));}catch(e){}
if(frameMode&&kidRoute){try{kidRoute.postMessage({lq:1,t:'enter',a:!!autoPlay},'*');if(fitMode!=='contain'||zoomV!==1)kidRoute.postMessage({lq:1,t:'cmd',f:'fit',a:[fitMode,zoomV]},'*');}catch(e){}}
if(hiccup||autoPlay){allowUntil=Date.now()+2500;if(!frameMode&&v.paused&&!v.ended)doPlay(v);setTimeout(function(){if(pipOn&&vid===v&&v.paused&&!v.ended&&!userPaused)doPlay(v);},280);setTimeout(function(){if(pipOn&&vid===v&&v.paused&&!v.ended&&!userPaused)doPlay(v);},750);}
if(!isTop)setTimeout(pushKidInfo,30);
return true;
}
function exit(){
if(frameMode&&kidRoute){try{kidRoute.postMessage({lq:1,t:'exit'},'*');}catch(e){}}
frameMode=false;kidRoute=null;
var now=Date.now();
var activeV=(vid&&vid.isConnected)?vid:cur();
var recentlyMoved=lastPlayAt>0&&(now-lastPlayAt)<2500;
retVid=activeV;
retPlay=!!(activeV&&activeV.isConnected&&!userPaused&&(!activeV.paused||recentlyMoved)&&!activeV.ended);
retStart=now;
retUntil=retPlay?now+4500:0;
if(retPlay){
window.__aurexBgWasPlaying=true;
window.__aurexExplicitUserPause=false;
window.__aurexBgTransitionStart=now;
window.__aurexBgTransitionUntil=Math.max(window.__aurexBgTransitionUntil||0,now+4200);
}
pipOn=false;window.__lqPipOn=false;try{if(window.__aurexDark&&window.__aurexDark.syncPip)window.__aurexDark.syncPip(false);}catch(ed){}try{if(screen&&screen.orientation&&typeof screen.orientation.unlock==='function')screen.orientation.unlock();}catch(eo){}offX=0;offY=0;lastW=0;lastH=0;
try{if(vid){vid.removeEventListener('pause',onNativePause);vid.removeEventListener('play',onNativePlay);}}catch(e){}
stopWatchdog();
try{
var n=document.querySelectorAll('['+ATTR+'],['+ANC+']');
for(var i=0;i<n.length;i++){n[i].removeAttribute(ATTR);n[i].removeAttribute(ANC);}
for(var j=0;j<marked.length;j++){try{marked[j].removeAttribute(ANC);marked[j].removeAttribute(ATTR);}catch(e){}}
marked=[];
try{if(vid){vid.removeAttribute(ATTR);if('__lqOldPoster' in vid){if(vid.__lqOldPoster!==null)vid.setAttribute('poster',vid.__lqOldPoster);else vid.removeAttribute('poster');delete vid.__lqOldPoster;}}}catch(e){}
restoreImp();
fitMode='contain';zoomV=1;
if(st&&st.parentNode)st.parentNode.removeChild(st);try{ensureCueHideStyle(false);}catch(e){}
delete document.hidden;delete document.visibilityState;
}catch(e){}
st=null;vid=null;
if(retPlay&&retVid&&retVid.isConnected&&retVid.paused&&!retVid.ended){
doPlay(retVid);
}
try{requestAnimationFrame(function(){requestAnimationFrame(function(){
try{window.dispatchEvent(new Event('resize'));}catch(e){}
if(retPlay&&retVid&&retVid.isConnected&&retVid.paused&&!retVid.ended&&!userPaused)doPlay(retVid);
});});}catch(e){try{window.dispatchEvent(new Event('resize'));}catch(e2){}}
ytTry=0;ytStop=now+4500;
if(ytTimer)clearTimeout(ytTimer);
try{ytResync(0);}catch(e){}
ytTimer=setTimeout(ytPoll,80);
}
var ytTry=0,ytStop=0,ytTimer=0;
function ytPoll(){
ytTimer=0;
try{
if(pipOn||Date.now()>ytStop)return;
var guarding=retPlay&&retUntil&&Date.now()<retUntil&&!userPaused;
if(guarding&&retVid&&retVid.isConnected&&retVid.paused&&!retVid.ended){
var mp0=ytp();
allow=true;try{if(mp0&&mp0.playVideo)mp0.playVideo();}catch(e){}allow=false;
doPlay(retVid);
}
var done=ytResync(ytTry++);
if(done&&ytTry>3&&!guarding)return;
}catch(e){}
ytTimer=setTimeout(ytPoll,180);
}
function ytResync(stage){
try{
if(pipOn)return true;
var mp=document.getElementById('movie_player');
var v=(mp&&mp.querySelector&&mp.querySelector('video'))||document.querySelector('video');
if(!mp||!mp.getPlayerState||!v)return true;
var s=mp.getPlayerState();
var guarding=retPlay&&retUntil&&Date.now()<retUntil&&!userPaused;
if(guarding&&v.paused&&!v.ended){
allow=true;try{if(mp.playVideo)mp.playVideo();}catch(e){}allow=false;
doPlay(v);
setTimeout(sync_,80);
return false;
}
var playing=!v.paused&&!v.ended&&v.readyState>=2;
if(playing&&s!==1){
try{v.dispatchEvent(new Event('playing'));v.dispatchEvent(new Event('timeupdate'));}catch(e){}
try{mp.classList.remove('buffering-mode','ytp-buffering','unstarted-mode');}catch(e){}
if(mp.playVideo){allow=true;try{mp.playVideo();}catch(e){}allow=false;}
setTimeout(sync_,100);
return false;
}else if(userPaused&&v.paused&&!v.ended&&s===1&&mp.pauseVideo){
mp.pauseVideo();setTimeout(sync_,100);return false;
}
setTimeout(sync_,100);
return true;
}catch(e){return true;}
}
function ytBtn(){return document.querySelector('.ytp-play-button,button.player-control-play-pause-icon,.ytmCustomControlsPlayPauseButton');}
function sync_(){report();try{window.__aurexReport&&window.__aurexReport();}catch(e){}}
function toggle(){
if(fwd('toggle'))return;
var v=cur();if(!v)return;
swEnd(false);
var d=v.duration;var isEnd=!!(v.ended||(isFinite(d)&&d>0&&v.currentTime>=d-0.35));
var was=!v.paused&&!isEnd;
pipTransUntil=0;skipLoadUntil=0;
userPaused=was;
if(was){doPause(v);}else{if(isEnd){var p0=ytp();try{if(p0&&p0.seekTo&&!isAd(p0))p0.seekTo(0,true);else v.currentTime=0;}catch(es){try{v.currentTime=0;}catch(es2){}}}doPlay(v);}
report();
setTimeout(sync_,80);
setTimeout(function(){
var v2=cur();if(!v2)return;
if((!v2.paused&&!v2.ended)===was){
if(was)doPause(v2);else doPlay(v2);
}
sync_();
},500);
setTimeout(sync_,1200);
}
function pause(){if(fwd('pause'))return;swEnd(false);pipTransUntil=0;skipLoadUntil=0;userPaused=true;window.__aurexExplicitUserPause=true;window.__aurexExplicitPauseUntil=Date.now()+1400;if(window.__axMedia&&window.__axMedia.pause){try{window.__axMedia.pause();}catch(e){}}else{var v=cur();if(v)doPause(v);}setTimeout(report,120);}
function resume(){if(fwd('resume'))return;if(window.__aurexExplicitPauseUntil&&Date.now()<window.__aurexExplicitPauseUntil)return;var v=cur();if(pipTransUntil&&Date.now()<pipTransUntil&&!window.__aurexExplicitUserPause)userPaused=false;if(v&&v.paused&&!v.ended&&!userPaused&&!window.__aurexExplicitUserPause){var mp=ytp();allow=true;try{if(mp&&mp.playVideo)mp.playVideo();}catch(e){}allow=false;doPlay(v);}setTimeout(report,120);}
function frames(v){try{var q=v.getVideoPlaybackQuality&&v.getVideoPlaybackQuality();return q?q.totalVideoFrames:-1;}catch(e){return -1;}}
var reviveBusy=0;
function revive(force){
if(!pipOn)return;
if(fwd('revive',[!!force]))return;
offX=0;offY=0;applyLayout();
var v=cur();if(!v||v.ended)return;
if(v.paused&&!userPaused&&!window.__aurexExplicitUserPause)doPlay(v);
try{
var baseT=zoomV===1?'translateZ(0.01px)':'scale('+zoomV+') translateZ(0.01px)';
imp(v,'transform',baseT);
void v.offsetHeight;
requestAnimationFrame(function(){if(pipOn&&vid===v){offX=0;offY=0;applyLayout();}});
}catch(e){}
if(v.paused||isAd(ytp()))return;
var now=Date.now();
if(now<reviveBusy)return;
reviveBusy=now+1100;
var f0=frames(v),t0=v.currentTime;
if(f0<0)return;
setTimeout(function(){
if(!pipOn)return;
var v2=cur();if(!v2||v2.paused||v2.ended)return;
if(frames(v2)>f0)return;
if(v2.readyState<3||v2.currentTime-t0<0.25)return;
var f1=frames(v2),t1=v2.currentTime;
try{
allow=true;
var ct=v2.currentTime;
if(isFinite(ct)&&ct>0.1)v2.currentTime=ct;
allow=false;
}catch(e){allow=false;}
setTimeout(function(){
if(!pipOn)return;
var v3=cur();if(!v3||v3.paused||v3.ended)return;
if(frames(v3)>f1)return;
if(v3.readyState<3||v3.currentTime-t1<0.25)return;
try{
allow=true;v3.pause();
setTimeout(function(){
if(!pipOn||vid!==v3||userPaused||window.__aurexExplicitUserPause){allow=false;return;}
doPlay(v3);
},40);
}catch(e2){allow=false;}
},600);
},450);
}
function seek(d){
if(fwd('seek',[d]))return;
var v=cur();if(!v)return;
var t=v.currentTime+d;
if(isFinite(v.duration))t=Math.min(t,Math.max(0,v.duration-0.25));
v.currentTime=Math.max(0,t);
}
['play','playing','pause','ended','emptied','loadedmetadata','resize','volumechange','waiting','stalled','canplay','loadstart'].forEach(function(ev){
document.addEventListener(ev,function(e){
var t=e.target;
if(!t||t.tagName!=='VIDEO')return;
if(ev==='pause'||ev==='ended'||ev==='emptied')setTimeout(report,160);else report();
},true);
});
setInterval(function(){if(!pipOn&&!document.hidden&&(last||document.getElementsByTagName('video').length>0))report();},4000);
function pushKidInfo(allowNonPip){if(!isTop&&!frameMode&&(pipOn||allowNonPip)){try{var iv=info();if(iv)window.parent.postMessage({lq:1,t:'info',v:iv},'*');}catch(e){}}}
var kidTick=0;
if(!isTop){(function kidLoop(){
var delay=2000;
if(!frameMode){
if(pipOn){
delay=220;
pushKidInfo(false);
if((++kidTick%3)===0){
try{var qv=qualities();if(qv)window.parent.postMessage({lq:1,t:'quals',v:qv},'*');}catch(e){}
try{var cv=captions();if(cv)window.parent.postMessage({lq:1,t:'caps',v:cv},'*');}catch(e){}
}
}else if(!document.hidden&&document.getElementsByTagName('video').length>0){
var kv=cur();
if(kv&&kv.videoWidth>0&&(!kv.paused||kv.currentTime>1.5))pushKidInfo(true);
}
}
setTimeout(kidLoop,delay);
})();}
function ytp(){return document.getElementById('movie_player')||document.getElementById('shorts-player')||document.querySelector('.html5-video-player');}
function isAd(p){try{return !!(p&&p.classList&&(p.classList.contains('ad-showing')||p.classList.contains('ad-interrupting')));}catch(e){return false;}}
function pickSync(){
var v=(vid&&vid.isConnected)?vid:null;
if(!v)v=playingVideo();
if(!v&&last&&last.isConnected)v=last;
if(!v){
var vs=document.getElementsByTagName('video'),big=-1;
for(var i=0;i<vs.length;i++){var a=area(vs[i]);if(vs[i].videoWidth>0&&a>big){v=vs[i];big=a;}}
}
return v;
}
function grabFrame(v){
try{
var w=v.videoWidth,h=v.videoHeight;
if(!(w>0&&h>0)||v.readyState<2)return '';
var k=Math.min(1,960/Math.max(w,h)),c=document.createElement('canvas');
c.width=Math.max(1,Math.round(w*k));c.height=Math.max(1,Math.round(h*k));
c.getContext('2d').drawImage(v,0,0,c.width,c.height);
return c.toDataURL('image/jpeg',0.7)||'';
}catch(e){return '';}
}
function syncOut(keep,fr){
try{
if(frameMode&&pipOn)return JSON.stringify({ok:false});
var v=pickSync();
if(!v)return JSON.stringify({ok:false});
var shot=fr?grabFrame(v):'';
var p=ytp(),t=v.currentTime,ad=isAd(p);
if(p&&p.getCurrentTime&&!ad){var c=p.getCurrentTime();if(isFinite(c)&&c>=0)t=c;}
var live=!isFinite(v.duration)||v.duration<=0;
var playing=!v.paused&&!v.ended;
if(syncIv){clearInterval(syncIv);syncIv=0;}
syncVid=v;
if(!keep){
holdVid=v;hold=true;
allow=true;
try{if(p&&p.pauseVideo)p.pauseVideo();}catch(e){}
try{v.pause();}catch(e){}
allow=false;
retUntil=0;
setTimeout(report,160);
}
return JSON.stringify({ok:true,t:(ad||live)?-1:t,playing:playing,live:live,ad:ad,f:shot,d:(ad||live)?-1:v.duration});
}catch(e){return JSON.stringify({ok:false});}
}
function syncIn(t,play){
try{
if(frameMode&&pipOn)return false;
hold=false;
var v=(syncVid&&syncVid.isConnected)?syncVid:pickSync();
syncVid=null;holdVid=null;
if(!v)return false;
if(syncIv){clearInterval(syncIv);syncIv=0;}
var p=ytp(),ad=isAd(p),ytOk=!!(p&&p.seekTo&&p.getCurrentTime&&!ad);
allow=true;
if(isFinite(t)&&t>=0&&!ad){
try{if(ytOk)p.seekTo(t,true);else v.currentTime=t;}catch(e){try{v.currentTime=t;}catch(e2){}}
}
allow=false;
if(play){
var nowS=Date.now();
userPaused=false;
retVid=v;retPlay=true;retStart=nowS;retUntil=nowS+4500;
window.__aurexBgWasPlaying=true;
window.__aurexExplicitUserPause=false;
window.__aurexBgTransitionStart=nowS;
window.__aurexBgTransitionUntil=Math.max(window.__aurexBgTransitionUntil||0,nowS+4500);
allow=true;try{if(ytOk&&p.playVideo)p.playVideo();}catch(e){}allow=false;
doPlay(v);
var n=0,iv=setInterval(function(){
n++;
try{
if(!v.isConnected||n>14||hold||userPaused){clearInterval(iv);if(syncIv===iv)syncIv=0;return;}
if(isFinite(t)&&t>=0&&!isAd(p)&&v.currentTime<t-1.5&&!v.seeking){allow=true;try{if(ytOk)p.seekTo(t,true);else v.currentTime=t;}catch(e){}allow=false;}
if(v.paused&&!v.ended){allow=true;try{if(ytOk&&p.playVideo)p.playVideo();}catch(e){}allow=false;doPlay(v);}
}catch(e){clearInterval(iv);}
},220);
syncIv=iv;
}
setTimeout(sync_,150);setTimeout(sync_,900);
return true;
}catch(e){return false;}
}
function stampTopUrl(raw){
if(!raw||!isTop)return raw;
try{var o=JSON.parse(raw);o.u=location.href||'';return JSON.stringify(o);}catch(e){return raw;}
}
function info(){
try{
if(frameMode&&pipOn)return (Date.now()-kidInfoAt<6000)?stampTopUrl(kidInfo):'';
var v=cur();
if(!v)return (isTop&&kidInfo&&(Date.now()-kidInfoAt<8000))?stampTopUrl(kidInfo):'';
var d=v.duration;if(!isFinite(d)||d<=0)d=0;
var swing=(swHold||window.__lqSrc==='pending')?1:0;
var isEnd=!!(v.ended||(d>0&&v.paused&&v.currentTime>=d-0.25));
var pl=swHold?(swHold.was?1:0):(window.__lqSrc==='pending'?(userPaused?0:1):((v.paused||isEnd)?0:1));
var bf=swHold?(swHold.was?1:0):(window.__lqSrc==='pending'?1:((!v.paused&&!isEnd&&v.readyState<3)?1:0));
var ccL=readLiveCaptions(v);
return JSON.stringify({t:v.currentTime,d:d,p:pl,e:isEnd?1:0,r:v.playbackRate||1,
b:bf,s:swing,ad:isAd(ytp())?1:0,dec:isDecorativeVid(v)?1:0,aud:isAudibleVid(v)?1:0,
rs:v.readyState|0,vf:frames(v),
w:v.videoWidth|0,h:v.videoHeight|0,u:isTop?(location.href||''):'',cc:ccL});
}catch(e){return '';}
}
function seekAbs(t){
if(fwd('seekAbs',[t]))return;
var v=cur();if(!v)return;var p=ytp();
try{if(v.preload==='none')v.preload='auto';}catch(e){}
try{if(p&&p.seekTo&&!isAd(p))p.seekTo(t,true);else v.currentTime=t;}catch(e){try{v.currentTime=t;}catch(e2){}}
if(!userPaused&&v.paused&&!v.ended)doPlay(v);
pushKidInfo();setTimeout(function(){report();pushKidInfo();},60);
}
function rate(r){
if(fwd('rate',[r]))return;
var v=cur();if(!v)return;var p=ytp();
try{if(r<=2&&p&&p.setPlaybackRate&&!isAd(p))p.setPlaybackRate(r);}catch(e){}
try{v.playbackRate=Math.min(Math.max(r,0.25),16);}catch(e){}
}
function setPlay(b){if(fwd('setPlay',[b]))return;var v=cur();if(!v)return;swEnd(false);var p=ytp();var jw=null;try{if(typeof window.jwplayer==='function'){var j0=window.jwplayer();if(j0&&j0.play&&j0.pause)jw=j0;}}catch(ej){}if(!b){pipTransUntil=0;skipLoadUntil=0;retUntil=0;retPlay=false;window.__aurexBgTransitionUntil=0;window.__aurexExplicitUserPause=true;if(syncIv){clearInterval(syncIv);syncIv=0;}userPaused=true;allow=true;try{if(p&&p.pauseVideo&&!isAd(p))p.pauseVideo();}catch(e1){}try{if(jw)jw.pause(true);}catch(e2){}allow=false;doPause(v);}else{window.__aurexExplicitUserPause=false;userPaused=false;var vd=v.duration;var isEnd=!!(v.ended||(isFinite(vd)&&vd>0&&v.currentTime>=vd-0.35));try{if(v.muted&&v.volume>0)v.muted=false;}catch(e0){}if(isEnd){try{if(p&&p.seekTo&&!isAd(p))p.seekTo(0,true);else v.currentTime=0;}catch(eSeek){try{v.currentTime=0;}catch(eS2){}}}allow=true;try{if(p&&p.playVideo&&!isAd(p))p.playVideo();}catch(e3){}try{if(jw)jw.play(true);}catch(e4){}allow=false;doPlay(v);}pushKidInfo();setTimeout(function(){report();pushKidInfo();},100);}
function mute(m){if(fwd('mute',[m]))return;try{window.__axYtUserMutedKey=m?((location.pathname||'')+(location.search||'')):'';}catch(em){}var v=cur();if(v)try{v.muted=!!m;}catch(e){}}
var fitMode='contain',zoomV=1,fitAnimActive=false,fitAnimTimer=0;
function computeFitTransform(v,m,z){
var zz=(typeof z==='number'&&isFinite(z)&&z>0.5)?z:1;
var vw=window.innerWidth||document.documentElement.clientWidth||0;
var vh=window.innerHeight||document.documentElement.clientHeight||0;
var vidW=(v&&v.videoWidth)|0,vidH=(v&&v.videoHeight)|0;
if(!(vw>0&&vh>0&&vidW>0&&vidH>0)){
return zz===1?'none':'scale('+zz.toFixed(4)+')';
}
var scrA=vw/vh,vidA=vidW/vidH;
var dispW,dispH;
if(vidA>scrA){dispW=vw;dispH=vw/vidA;}else{dispH=vh;dispW=vh*vidA;}
var sx=1,sy=1;
if(m==='cover'){
var cov=Math.max(vw/dispW,vh/dispH);
if(cov<1.04)cov=1.12;
sx=cov;sy=cov;
}else if(m==='fill'){
var fx=vw/dispW,fy=vh/dispH;
var maxDistort=1.16;
if(fx>fy*maxDistort){var base=fx/maxDistort;sx=fx;sy=base;}
else if(fy>fx*maxDistort){var base2=fy/maxDistort;sx=base2;sy=fy;}
else{sx=fx;sy=fy;}
}
sx*=zz;sy*=zz;
if(Math.abs(sx-1)<0.002&&Math.abs(sy-1)<0.002)return 'none';
if(Math.abs(sx-sy)<0.002)return 'scale('+sx.toFixed(4)+')';
return 'scale('+sx.toFixed(4)+','+sy.toFixed(4)+')';
}
function fit(m,z){
var prevM=fitMode;
fitMode=m||'contain';zoomV=(typeof z==='number'&&isFinite(z)&&z>0.5)?z:1;
if(fwd('fit',[fitMode,zoomV]))return;
var v=cur();if(!v)return;
try{
var animate=(prevM!==fitMode);
if(animate){
fitAnimActive=true;
clearTimeout(fitAnimTimer);
imp(v,'transition','transform 240ms cubic-bezier(0.22,1,0.36,1)');
fitAnimTimer=setTimeout(function(){fitAnimActive=false;try{if(v&&v.isConnected)imp(v,'transition','none');}catch(e){}},260);
}else{
fitAnimActive=false;
imp(v,'transition','none');
}
imp(v,'object-fit','contain');
imp(v,'transform-origin','center center');
imp(v,'transform',computeFitTransform(v,fitMode,zoomV));
}catch(e){}
}
var YQH={hd2160:2160,hd1440:1440,hd1080:1080,hd720:720,large:480,medium:360,small:240,tiny:144};
var qForced='',domSources=[];
function ytQ(){var p=ytp();return(p&&p.getAvailableQualityLevels&&p.setPlaybackQuality)?p:null;}
function jwQ(){
try{
if(!window.jwplayer)return null;
var j=window.jwplayer();
if(!(j&&j.getQualityLevels&&j.setCurrentQuality&&j.getQualityLevels().length>1))j=window.jwplayer(0);
return(j&&j.getQualityLevels&&j.setCurrentQuality&&j.getQualityLevels().length>1)?j:null;
}catch(e){return null;}
}
function inferLvlH(lv){
if(!lv)return 0;
var h=(lv.height|0)||0;
if(h>=144)return h;
var name=String(lv.name||lv.label||'').toLowerCase();
if(name){
var nm=name.match(/(2160|1440|1080|720|540|480|360|240|144)p?/);
if(nm)return parseInt(nm[1],10)||0;
if(/4k|uhd/.test(name))return 2160;
if(/2k|qhd/.test(name))return 1440;
if(/fhd|full\s*hd/.test(name))return 1080;
if(/\bhd\b/.test(name))return 720;
}
var lu=Array.isArray(lv.url)?(lv.url[0]||''):(lv.url||lv.uri||'');
if(lu){
var um=String(lu).match(/(?:^|[^0-9])(2160|1440|1080|720|540|480|360|240|144)p?(?:[^0-9]|$)/i);
if(um)return parseInt(um[1],10)||0;
}
var bw=(lv.bitrate||lv.bandwidth||0)|0;
if(bw>0){
return bw>=12000000?2160:(bw>=7500000?1440:(bw>=3800000?1080:(bw>=1800000?720:(bw>=800000?480:360))));
}
return 0;
}
function isHlsObj(h){
return !!(h&&typeof h==='object'&&Array.isArray(h.levels)&&h.levels.length>1&&('currentLevel' in h));
}
function syncDiscoveredHlsToBridge(hl){
try{
if(!isHlsObj(hl))return;
window.__axHlsInst=hl;
var lvls=hl.levels;
var mUrl=(typeof hl.url==='string'&&hl.url)?hl.url:(window.__axHlsMaster&&window.__axHlsMaster.url)||'';
if(!mUrl&&lvls[0]){
var u0=Array.isArray(lvls[0].url)?(lvls[0].url[0]||''):(lvls[0].url||lvls[0].uri||'');
if(u0)mUrl=u0;
}
var vars=[],seenH={},lines=['#EXTM3U'];
for(var i=0;i<lvls.length;i++){
var lv=lvls[i];if(!lv)continue;
var lu=Array.isArray(lv.url)?(lv.url[0]||''):(lv.url||lv.uri||'');
var bw=(lv.bitrate|0)||0;
var h=inferLvlH(lv);
var w=(lv.width|0)||(h>0?Math.round(h*16/9):0);
if(lu){
var inf='#EXT-X-STREAM-INF:BANDWIDTH='+(bw>0?bw:1000000);
if(w>0&&h>0)inf+=',RESOLUTION='+w+'x'+h;
if(lv.name)inf+=',NAME="'+String(lv.name).replace(/"/g,'')+'"';
lines.push(inf);
lines.push(lu);
}
if(h>=144&&!seenH[h]){seenH[h]=1;vars.push({h:h,bw:bw,url:lu});}
}
if(vars.length>0){
vars.sort(function(a,b){return b.h-a.h;});
window.__axHlsMaster={url:mUrl||location.href,variants:vars,ts:Date.now()};
}
var br=window.AurexFlutterMedia;
if(br&&lines.length>2&&mUrl&&mUrl.indexOf('http')===0){
var key=mUrl+'|'+vars.length;
if(window.__axPipHlsSynced!==key){
window.__axPipHlsSynced=key;
var syn=lines.join('\n');
if(br.onHlsManifestFromOrigin)br.onHlsManifestFromOrigin(mUrl,syn,location.href,location.origin);
else if(br.onHlsManifestFrom)br.onHlsManifestFrom(mUrl,syn,location.href);
else if(br.onHlsManifest)br.onHlsManifest(mUrl,syn);
}
}
}catch(e){}
}
function extractPlayerFromObj(obj,depth){
if(!obj||typeof obj!=='object'||depth>4)return null;
if(isHlsObj(obj))return obj;
if(typeof obj.getVariantTracks==='function'&&typeof obj.selectVariantTrack==='function')return {__shaka:obj};
if(typeof obj.getBitrateInfoListFor==='function'&&typeof obj.setQualityFor==='function')return {__dash:obj};
var props=['hls','_hls','hlsInstance','hlsPlayer','mediaPlayer','player','engine','provider','instance','current'];
for(var pi=0;pi<props.length;pi++){
var pv;try{pv=obj[props[pi]];}catch(e){continue;}
if(!pv||typeof pv!=='object')continue;
if(isHlsObj(pv))return pv;
if(typeof pv.getVariantTracks==='function'&&typeof pv.selectVariantTrack==='function')return {__shaka:pv};
if(typeof pv.getBitrateInfoListFor==='function'&&typeof pv.setQualityFor==='function')return {__dash:pv};
if(pv.hls&&isHlsObj(pv.hls))return pv.hls;
if(pv._hls&&isHlsObj(pv._hls))return pv._hls;
if(pv.instance&&isHlsObj(pv.instance))return pv.instance;
}
return null;
}
function walkForHls(startEl){
try{
var el=startEl;
for(var step=0;el&&step<12;step++,el=el.parentElement){
var direct=extractPlayerFromObj(el,0);
if(direct)return direct;
if(el.qualities&&typeof el.qualities.length==='number'&&el.qualities.length>1)return {__vidstack:el};
var keys=Object.keys(el);
for(var ki=0;ki<keys.length;ki++){
var k=keys[ki];
if(k.indexOf('__reactFiber')===0||k.indexOf('__reactInternalInstance')===0){
var fib=el[k];
for(var fStep=0;fib&&fStep<24;fStep++,fib=fib['return']){
var ms=fib.memoizedState;
for(var hStep=0;ms&&hStep<24;hStep++,ms=ms.next){
var mv=ms.memoizedState;
if(!mv||typeof mv!=='object')continue;
var found=extractPlayerFromObj(mv,0);
if(found)return found;
if(mv.current&&typeof mv.current==='object'){
var found2=extractPlayerFromObj(mv.current,0);
if(found2)return found2;
}
}
if(fib.memoizedProps&&typeof fib.memoizedProps==='object'){
var fp=extractPlayerFromObj(fib.memoizedProps,0);
if(fp)return fp;
}
}
}else if(k==='__vue__'||k==='__vueParentComponent'){
var vc=el[k];
if(vc){
var vf=extractPlayerFromObj(vc,0)||extractPlayerFromObj(vc.setupState,0)||extractPlayerFromObj(vc.ctx,0)||extractPlayerFromObj(vc.proxy,0);
if(vf)return vf;
}
}
}
}
}catch(e){}
return null;
}
function hlsQ(){
try{
var v=cur();
var cands=[window.__axHlsInst,window.hls,window.hlsPlayer,window.HlsPlayer,window.art&&window.art.hls,window.dp&&window.dp.hls,window.plyr&&window.plyr.hls,window.xplayer&&window.xplayer.hls,window.xplayer&&window.xplayer._hls,window.player&&window.player.hls,window.player&&window.player._hls,v&&v.hls,v&&v._hls];
for(var i=0;i<cands.length;i++){
if(isHlsObj(cands[i])){syncDiscoveredHlsToBridge(cands[i]);return cands[i];}
}
var walked=walkForHls(v);
if(walked){
if(isHlsObj(walked))syncDiscoveredHlsToBridge(walked);
return walked;
}
try{
var keys=Object.keys(window);
for(var ki=0;ki<keys.length&&ki<160;ki++){
var kv=window[keys[ki]];
if(!kv||typeof kv!=='object')continue;
if(isHlsObj(kv)){syncDiscoveredHlsToBridge(kv);return kv;}
if(kv.hls&&isHlsObj(kv.hls)){syncDiscoveredHlsToBridge(kv.hls);return kv.hls;}
if(typeof kv.getVariantTracks==='function'&&typeof kv.selectVariantTrack==='function')return {__shaka:kv};
if(typeof kv.getBitrateInfoListFor==='function'&&typeof kv.setQualityFor==='function')return {__dash:kv};
}
}catch(e1){}
try{
if(window.videojs&&window.videojs.getAllPlayers){
var ps=window.videojs.getAllPlayers()||[];
for(var p=0;p<ps.length;p++){
var t=ps[p]&&ps[p].tech_&&ps[p].tech_.vhs;
if(t&&t.representations&&t.representations().length>1)return {__vhs:t};
}
}
}catch(e2){}
}catch(e){}
return null;
}
function vjsQ(){
try{
if(!window.videojs||!window.videojs.getAllPlayers)return null;
var ps=window.videojs.getAllPlayers()||[];
for(var i=0;i<ps.length;i++){
var p=ps[i];if(!p)continue;
if(p.qualityLevels){
var ql=p.qualityLevels();
if(ql&&ql.length>1)return {p:p,ql:ql};
}
}
}catch(e){}
return null;
}
function parseH(label,url){
var s=String(label||'');
if(/4k|uhd/i.test(s))return 2160;
if(/2k|qhd/i.test(s))return 1440;
var m=s.match(/(\d{3,4})\s*p?/i);
if(m){var v=parseInt(m[1],10);if(v>=144&&v<=4320)return v;}
var u=String(url||'');
var um=u.match(/(?:^|[^0-9])(2160|1440|1080|720|540|480|360|240)p?(?:[^0-9]|$)/i);
if(um)return parseInt(um[1],10);
return 0;
}
function collectDomSources(v){
var out=[],seen={};
function push(h,u){
if(!u||typeof u!=='string')return;
u=u.trim();
if(!u||u.indexOf('blob:')===0||u.indexOf('data:')===0)return;
try{u=new URL(u,document.baseURI).href;}catch(e){}
if(u.indexOf('http')!==0)return;
if(!(h>0))h=parseH('',u);
if(!(h>=144&&h<=2160))return;
if(seen[h])return;
seen[h]=1;
out.push({h:h,u:u});
}
try{
if(v&&v.getElementsByTagName){
var ss=v.getElementsByTagName('source');
for(var i=0;i<ss.length;i++){
var el=ss[i],u=el.getAttribute('src')||el.src||'';
var h=parseH(el.getAttribute('label')||el.getAttribute('title')||el.getAttribute('data-res')||el.getAttribute('res')||el.getAttribute('size')||'',u);
push(h,u);
}
}
var ks=Object.keys(window);
for(var k=0;k<ks.length;k++){
if(ks[k].indexOf('flashvars_')===0){
var fv=window[ks[k]],md=fv&&fv.mediaDefinitions;
if(Array.isArray(md)){
for(var j=0;j<md.length;j++){
var d=md[j];if(!d||!d.videoUrl)continue;
if(d.format==='mp4'){
var qh=Array.isArray(d.quality)?parseH(d.quality[0],d.videoUrl):parseH(d.quality,d.videoUrl);
push(qh,d.videoUrl);
}
}
}
break;
}
}
var xs=window.initials&&window.initials.xplayerSettings&&window.initials.xplayerSettings.sources;
if(xs){
var std=xs.standard&&xs.standard.h264;
if(Array.isArray(std))for(var a=0;a<std.length;a++){push(parseH(std[a].label||std[a].quality,std[a].url),std[a].url);}
var mp4=xs.mp4;
if(mp4&&typeof mp4==='object'){Object.keys(mp4).forEach(function(qk){push(parseH(qk,mp4[qk]),mp4[qk]);});}
}
var hp=window.html5player;
if(hp){
if(hp.url_high)push(720,hp.url_high);
if(hp.url_low)push(360,hp.url_low);
}
var sd=window.stream_data;
if(sd&&typeof sd==='object'){
['4k','2160p','1440p','1080p','720p','480p','320p','240p'].forEach(function(qk){
var val=sd[qk];
var u=Array.isArray(val)?val[0]:val;
if(u)push(parseH(qk,u),u);
});
}
}catch(e){}
out.sort(function(a,b){return b.h-a.h;});
return out;
}
function qualities(){
try{
if(frameMode&&pipOn)return (Date.now()-kidQAt<5000)?kidQ:'';
var v=cur(),out={k:'',l:[],c:'',a:1,w:v?v.videoWidth:0,h:v?v.videoHeight:0};
var y=ytQ();
if(y){
var lv=y.getAvailableQualityLevels()||[],seen={},i;
for(i=0;i<lv.length;i++){var id=lv[i],hh=YQH[id];if(!hh||seen[id])continue;seen[id]=1;out.l.push({i:id,h:hh});}
out.l.sort(function(a,b){return b.h-a.h;});
if(out.l.length>0){
out.k='yt';
try{
var pr=(y.getPlayerResponse&&y.getPlayerResponse())||window.ytInitialPlayerResponse,af=pr&&pr.streamingData&&pr.streamingData.adaptiveFormats,sx={},xs=[];
if(af)for(var q=0;q<af.length;q++){var fh=af[q]&&af[q].height|0,fw=af[q]&&af[q].width|0,sh=(fw>0&&fh>0)?Math.min(fw,fh):fh,lg=(fw>0&&fh>0)?Math.max(fw,fh):fh*16/9,t=(lg>=3800||sh>=2100)?2160:(lg>=2500||sh>=1400)?1440:0;if(t>=1440&&sh<=2160&&!sx[t]){sx[t]=1;xs.push(t);}}
xs.sort(function(a,b){return b-a;});out.x=xs;
}catch(e){}
var ok=false;for(i=0;i<out.l.length;i++)if(out.l[i].i===qForced)ok=true;
if(ok){out.a=0;out.c=qForced;}else qForced='';
return JSON.stringify(out);
}
}
var jw=jwQ();
if(jw){
var jl=jw.getQualityLevels(),jc=jw.getCurrentQuality();
out.k='jw';
for(var n=0;n<jl.length;n++){
var lb=String(jl[n]&&jl[n].label||'');
if(/auto/i.test(lb)){if(n===jc)out.a=1;continue;}
var jh=parseH(lb,jl[n]&&jl[n].file);if(!(jh>0))continue;
out.l.push({i:String(n),h:jh});
if(n===jc){out.a=0;out.c=String(n);}
}
out.l.sort(function(a,b){return b.h-a.h;});
if(out.l.length>1)return JSON.stringify(out);
out.l=[];
}
var vj=vjsQ();
if(vj){
var ql=vj.ql,seenV={},enCnt=0,selV='';
out.k='vjs';
for(var vi=0;vi<ql.length;vi++){
var vh=ql[vi]&&ql[vi].height|0;
if(!(vh>0)||seenV[vh])continue;seenV[vh]=1;
out.l.push({i:'v'+vh,h:vh});
if(ql[vi].enabled){enCnt++;selV='v'+vh;}
}
out.l.sort(function(a,b){return b.h-a.h;});
if(enCnt===1&&selV){out.a=0;out.c=selV;}
if(out.l.length>1)return JSON.stringify(out);
out.l=[];
}
var hl=hlsQ();
if(hl){
out.k='hls';
var seenH={};
if(hl.__vhs){
var reps=hl.__vhs.representations()||[];
for(var r=0;r<reps.length;r++){
var rh=reps[r]&&reps[r].height|0;
if(!(rh>0)||seenH[rh])continue;seenH[rh]=1;
out.l.push({i:'v'+rh,h:rh});
}
}else if(hl.__shaka){
var sts=hl.__shaka.getVariantTracks()||[];
for(var si=0;si<sts.length;si++){
var sh=(sts[si]&&sts[si].height)|0;
if(!(sh>0)||seenH[sh])continue;seenH[sh]=1;
out.l.push({i:'s'+sts[si].id,h:sh});
if(sts[si].active&&hl.__shaka.getConfiguration&&!hl.__shaka.getConfiguration().abr.enabled){out.a=0;out.c='s'+sts[si].id;}
}
}else if(hl.__dash){
var dbs=hl.__dash.getBitrateInfoListFor('video')||[];
for(var di=0;di<dbs.length;di++){
var dh=(dbs[di]&&dbs[di].height)|0;
if(!(dh>0)||seenH[dh])continue;seenH[dh]=1;
out.l.push({i:'d'+dbs[di].qualityIndex,h:dh});
}
try{
var dCfg=hl.__dash.getSettings&&hl.__dash.getSettings();
var dAuto=!(dCfg&&dCfg.streaming&&dCfg.streaming.abr&&dCfg.streaming.abr.autoSwitchBitrate&&dCfg.streaming.abr.autoSwitchBitrate.video===false);
if(!dAuto){out.a=0;out.c='d'+hl.__dash.getQualityFor('video');}
}catch(eD){}
}else if(hl.__vidstack){
var vqs=hl.__vidstack.qualities;
for(var vi=0;vi<vqs.length;vi++){
var vh=(vqs[vi]&&vqs[vi].height)|0;
if(!(vh>0)||seenH[vh])continue;seenH[vh]=1;
out.l.push({i:'q'+vi,h:vh});
if(vqs[vi].selected&&!vqs.auto){out.a=0;out.c='q'+vi;}
}
}else{
for(var m=0;m<hl.levels.length;m++){
var lh=inferLvlH(hl.levels[m]);
if(!(lh>0)||seenH[lh])continue;seenH[lh]=1;
out.l.push({i:String(m),h:lh});
}
var man=(typeof hl.manualLevel==='number')?hl.manualLevel:((typeof hl.currentLevel==='number'&&hl.autoLevelEnabled===false)?hl.currentLevel:-1);
if(man>=0){out.a=0;out.c=String(man);}
}
out.l.sort(function(a,b){return b.h-a.h;});
"""
private val PIP_JS_P3 = """if(out.l.length>1)return JSON.stringify(out);
out.l=[];
}
if(window.__axHlsMaster&&Array.isArray(window.__axHlsMaster.variants)&&window.__axHlsMaster.variants.length>1){
out.k='hls';
var seenM={};
for(var mi=0;mi<window.__axHlsMaster.variants.length;mi++){
var mh=window.__axHlsMaster.variants[mi].h|0;
if(!(mh>0)||seenM[mh])continue;seenM[mh]=1;
out.l.push({i:'m'+mh,h:mh});
}
out.l.sort(function(a,b){return b.h-a.h;});
if(out.l.length>1)return JSON.stringify(out);
out.l=[];
}
domSources=collectDomSources(v);
if(domSources.length>1){
out.k='dom';
var curSrc=(v&&(v.currentSrc||v.src))||'';
var curH=(v&&v.videoWidth>0&&v.videoHeight>0)?Math.min(v.videoWidth,v.videoHeight):(v?v.videoHeight:0);
for(var di=0;di<domSources.length;di++){
out.l.push({i:'d'+di,h:domSources[di].h});
if(curSrc&&curSrc===domSources[di].u){out.a=0;out.c='d'+di;}
}
if(out.a===1&&qForced&&qForced.indexOf('d')===0){out.a=0;out.c=qForced;}
if(out.a===1&&curH>0){
for(var dj=0;dj<domSources.length;dj++){
if(Math.abs(domSources[dj].h-curH)<=24){out.a=0;out.c='d'+dj;break;}
}
}
return JSON.stringify(out);
}
return JSON.stringify({k:'',l:[],c:'',a:1,w:out.w,h:out.h});
}catch(e){return '';}
}
var swHold=null,swTok=0;
function swEnd(resume){
var h=swHold;if(!h)return;
swHold=null;swTok++;
if(!resume)return;
var v=h.v;if(!v||!v.isConnected)return;
userPaused=false;
var p=ytp();
allow=true;try{if(p&&p.playVideo&&!isAd(p))p.playVideo();}catch(e){}allow=false;
doPlay(v);
var again=function(){try{if(!swHold&&v.isConnected&&v.paused&&!v.ended&&!userPaused){allow=true;try{if(p&&p.playVideo&&!isAd(p))p.playVideo();}catch(e){}allow=false;doPlay(v);}}catch(e){}};
setTimeout(again,350);setTimeout(again,1100);setTimeout(again,2200);
setTimeout(sync_,250);setTimeout(sync_,1200);
}
function swBegin(v){
var was=swHold?swHold.was:(!v.paused&&!v.ended);
var tok=++swTok;
swHold={v:v,was:was,t0:Date.now(),h0:v.videoHeight|0,saw:false};
if(was){userPaused=true;doPause(v);}
var iv=setInterval(function(){
var want=false;
try{
if(!swHold||swTok!==tok){clearInterval(iv);return;}
want=swHold.was;
var el=Date.now()-swHold.t0;
if(!v.isConnected){clearInterval(iv);swEnd(false);return;}
if(v.seeking||v.readyState<3)swHold.saw=true;
if((v.videoHeight|0)>0&&(v.videoHeight|0)!==swHold.h0)swHold.saw=true;
var ready=!v.seeking&&v.readyState>=3;
if(el>=12000||(ready&&el>=350&&(swHold.saw||el>=1500))){clearInterval(iv);swEnd(want);}
}catch(e){clearInterval(iv);swEnd(want);}
},80);
}
var qVeilEl=null,qVeilTok=0,qVeilIv=0;
function qVeilDrop(){
clearInterval(qVeilIv);qVeilIv=0;
var el=qVeilEl;qVeilEl=null;
if(!el)return;
try{
imp(el,'transition','opacity 200ms ease-out');
imp(el,'opacity','0');
setTimeout(function(){try{if(el.parentNode)el.parentNode.removeChild(el);}catch(e){}},230);
}catch(e){try{if(el.parentNode)el.parentNode.removeChild(el);}catch(e2){}}
}
function qVeilBegin(v){
try{
if(!v||!v.isConnected||!(v.videoWidth>0&&v.videoHeight>0))return;
var tok=++qVeilTok;
if(qVeilEl){try{if(qVeilEl.parentNode)qVeilEl.parentNode.removeChild(qVeilEl);}catch(e){}qVeilEl=null;}
clearInterval(qVeilIv);
var c=document.createElement('canvas');
c.id='__lqQVeil';
c.setAttribute(ATTR,'1');
c.width=v.videoWidth;c.height=v.videoHeight;
var ctx=c.getContext('2d');
if(!ctx)return;
ctx.drawImage(v,0,0,c.width,c.height);
var oz=(offX||offY)?true:false;
var ft=computeFitTransform(v,fitMode,zoomV);
var cs=[['position','fixed'],['left',offX+'px'],['top',offY+'px'],['right',oz?'auto':'0'],['bottom',oz?'auto':'0'],['width','100vw'],['height','100vh'],
['margin','0'],['padding','0'],['border','0'],['object-fit','contain'],['transform',ft],['transform-origin','center center'],
['background','#000'],['z-index','2147483647'],['opacity','1'],['visibility','visible'],['display','block'],['pointer-events','none'],['transition','none']];
for(var i=0;i<cs.length;i++)imp(c,cs[i][0],cs[i][1]);
(document.body||document.documentElement).appendChild(c);
qVeilEl=c;
var t0=Date.now(),h0=v.videoHeight|0,tStart=v.currentTime||0,sawChange=false;
qVeilIv=setInterval(function(){
if(tok!==qVeilTok){clearInterval(qVeilIv);return;}
var el=Date.now()-t0;
if(!v.isConnected||el>=2000){qVeilDrop();return;}
if(v.seeking||v.readyState<3)sawChange=true;
if((v.videoHeight|0)>0&&(v.videoHeight|0)!==h0)sawChange=true;
var advanced=Math.abs((v.currentTime||0)-tStart)>0.04;
var ready=!v.seeking&&v.readyState>=3&&(v.videoWidth|0)>0;
if(ready&&el>=220&&(sawChange||advanced||el>=650)){
if(typeof v.requestVideoFrameCallback==='function'){
clearInterval(qVeilIv);qVeilIv=0;
var done=false;
var finish=function(){if(done||tok!==qVeilTok)return;done=true;qVeilDrop();};
try{v.requestVideoFrameCallback(finish);}catch(e){finish();}
setTimeout(finish,280);
}else{qVeilDrop();}
}
},60);
}catch(e){}
}
function setQuality(id){
try{
id=String(id);
if(fwd('setQuality',[id]))return;
try{var m=location.href.match(/(?:[?&]v=|\/shorts\/|\/live\/)([A-Za-z0-9_-]{11})/);window.__axAutoQManualKey=m?('yt:'+m[1]):(location.href||'').split('#')[0];}catch(e){}
if(id.indexOf('d')===0){
var di=parseInt(id.slice(1),10);
var ds=domSources[di];
if(ds&&ds.u){qVeilBegin(cur());qForced=id;setSource(ds.u);}
return;
}
var y=ytQ();
if(y&&(id==='auto'||YQH[id])){
allowUntil=Date.now()+3500;
var ytWasPlaying=false;
var yv=cur();
try{ytWasPlaying=!!(yv&&!yv.paused&&!yv.ended);}catch(e){}
if(yv)qVeilBegin(yv);
if(id==='auto'){
qForced='';
try{y.setPlaybackQualityRange('tiny','hd2160');}catch(e){}
try{y.setPlaybackQuality('auto');}catch(e){}
}else{
qForced=id;
try{y.setPlaybackQualityRange(id,id);}catch(e){}
try{y.setPlaybackQuality(id);}catch(e){}
}
if(id!=='auto'){try{var ct=y.getCurrentTime();if(isFinite(ct)&&ct>=0&&!isAd(y))y.seekTo(ct,true);}catch(e){}}
if(ytWasPlaying){
var keepYtPlaying=function(){try{var v2=cur();if(v2&&v2.isConnected&&v2.paused&&!v2.ended&&!userPaused){allow=true;try{if(y.playVideo&&!isAd(y))y.playVideo();}catch(e){}allow=false;doPlay(v2);}}catch(e){}};
setTimeout(keepYtPlaying,180);setTimeout(keepYtPlaying,750);
}
setTimeout(sync_,400);setTimeout(sync_,1500);
return;
}
var hv=(id!=='auto')?cur():null;
if(hv){qVeilBegin(hv);swBegin(hv);}else allowUntil=Date.now()+3000;
var vj=vjsQ();
if(vj&&(id==='auto'||id.indexOf('v')===0)){
var wantH=(id==='auto')?0:parseInt(id.slice(1),10);
var ql=vj.ql;
for(var vi=0;vi<ql.length;vi++){
ql[vi].enabled=(wantH<=0)||((ql[vi].height|0)===wantH);
}
return;
}
var n=parseInt(id,10);
var jw=jwQ();
if(jw){
if(id==='auto'){var jl=jw.getQualityLevels();for(var i=0;i<jl.length;i++)if(/auto/i.test(String(jl[i]&&jl[i].label||''))){jw.setCurrentQuality(i);break;}}
else if(isFinite(n))jw.setCurrentQuality(n);
return;
}
var hl=hlsQ();
if(hl){
if(hl.__vhs){
var wantVh=(id==='auto')?0:parseInt(id.slice(1),10);
var reps=hl.__vhs.representations()||[];
for(var r=0;r<reps.length;r++)reps[r].enabled((wantVh<=0)||((reps[r].height|0)===wantVh));
}else if(hl.__shaka){
if(id==='auto'){
hl.__shaka.configure({abr:{enabled:true}});
}else{
var sid=parseInt(id.slice(1),10);
var sts=hl.__shaka.getVariantTracks()||[];
for(var si=0;si<sts.length;si++){
if(sts[si].id===sid){hl.__shaka.configure({abr:{enabled:false}});hl.__shaka.selectVariantTrack(sts[si],true);break;}
}
}
}else if(hl.__dash){
if(id==='auto'){
hl.__dash.updateSettings({streaming:{abr:{autoSwitchBitrate:{video:true}}}});
}else{
var did=parseInt(id.slice(1),10);
hl.__dash.updateSettings({streaming:{abr:{autoSwitchBitrate:{video:false}}}});
if(isFinite(did))hl.__dash.setQualityFor('video',did,true);
}
}else if(hl.__vidstack){
var vqs=hl.__vidstack.qualities;
if(id==='auto'){vqs.autoSelect();}
else{var qIdx=parseInt(id.slice(1),10);if(isFinite(qIdx)&&vqs[qIdx])vqs[qIdx].selected=true;}
}else{
var target=(id==='auto')?-1:(isFinite(n)?n:-1);
if(id.charAt(0)==='m'){
var wantH=parseInt(id.slice(1),10);
for(var li=0;li<hl.levels.length;li++){
if(inferLvlH(hl.levels[li])===wantH){target=li;break;}
}
}
hl.currentLevel=target;
if('nextLevel' in hl)hl.nextLevel=target;
if('loadLevel' in hl&&target>=0)hl.loadLevel=target;
}
}else if(id.charAt(0)==='m'&&window.__axHlsMaster&&Array.isArray(window.__axHlsMaster.variants)){
var mh=parseInt(id.slice(1),10);
var v=cur();
if(v){
for(var mi=0;mi<window.__axHlsMaster.variants.length;mi++){
if((window.__axHlsMaster.variants[mi].h|0)===mh&&window.__axHlsMaster.variants[mi].url){
var ct=v.currentTime||0,wasP=!v.paused;
v.src=window.__axHlsMaster.variants[mi].url;
try{v.currentTime=ct;}catch(eT){}
if(wasP)try{v.play();}catch(eP){}
break;
}
}
}
}
}catch(e){}
}
var srcTok=0;
function setSource(url,targetH){
try{
var th=parseInt(targetH,10)||0;
if(fwd('setSource',[url,th])){window.__lqSrc='ok';return 'start';}
var v=cur();if(!v||!url)return 'nov';
url=String(url);
var hl=hlsQ();
if(hl&&!hl.__vhs){
 var lvs=hl.levels||[];
 for(var li=0;li<lvs.length;li++){
  var lv=lvs[li],lu=(lv&&(lv.url&&(Array.isArray(lv.url)?lv.url[0]:lv.url)))||'';
  if(lu&&lu===url){hl.currentLevel=li;window.__lqSrc='ok';return 'start';}
 }
 var wh=th;
 if(!(wh>0)){
  var hm=url.match(/(?:^|[^0-9])(2160|1440|1080|720|540|480|360|240)p?(?:[^0-9]|$)/i);
  if(hm)wh=parseInt(hm[1],10);
 }
 if(wh>0){
  for(var lj=0;lj<lvs.length;lj++){
   var lh=lvs[lj]&&lvs[lj].height|0;
   if(lh>0&&Math.abs(lh-wh)<=24){hl.currentLevel=lj;window.__lqSrc='ok';return 'start';}
  }
 }
 if(typeof hl.loadSource==='function'){
  var curT=v.currentTime||0,wasP=(!v.paused&&!v.ended)||!userPaused;
  try{
   hl.loadSource(url);
   if(curT>0.5)setTimeout(function(){try{v.currentTime=curT;}catch(e){}},350);
   if(wasP)setTimeout(function(){if(v.paused&&!v.ended&&!userPaused)doPlay(v);},450);
   window.__lqSrc='ok';
   return 'start';
  }catch(e){}
 }
}
if(url.indexOf('.m3u8')>=0){
var ct='';
try{ct=v.canPlayType('application/vnd.apple.mpegurl')||v.canPlayType('application/x-mpegURL')||'';}catch(e){}
if(!ct)return 'unsupported';
}
var tok=++srcTok;window.__lqSrc='pending';
var oldAttr=v.getAttribute('src'),t=v.currentTime||0,was=(!v.paused&&!v.ended)||!userPaused,rate=v.playbackRate||1,muted=v.muted;
var finished=false,timer=0;
userPaused=!was;
allowUntil=Date.now()+14000;
function off(){
try{v.removeEventListener('loadedmetadata',ok);v.removeEventListener('canplay',ok);v.removeEventListener('error',bad);}catch(e){}
if(timer){clearTimeout(timer);timer=0;}
}
function restore(){
try{v.playbackRate=rate;}catch(e){}
try{v.muted=muted;}catch(e){}
if(t>0.5){try{v.currentTime=t;}catch(e){}}
if(was){
userPaused=false;
try{doPlay(v);}catch(e){}
setTimeout(function(){if(tok===srcTok&&v.isConnected&&v.paused&&!v.ended&&!userPaused)doPlay(v);},320);
}
}
function ok(){
if(finished||tok!==srcTok)return;
finished=true;off();restore();window.__lqSrc='ok';
setTimeout(sync_,300);setTimeout(sync_,1200);
}
function bad(){
if(finished||tok!==srcTok)return;
finished=true;off();
try{if(oldAttr!==null)v.setAttribute('src',oldAttr);else v.removeAttribute('src');}catch(e){}
try{
var back=function(){try{v.removeEventListener('loadedmetadata',back);}catch(e){}restore();};
v.addEventListener('loadedmetadata',back);
v.load();
}catch(e){}
window.__lqSrc='fail';
}
v.addEventListener('loadedmetadata',ok);
v.addEventListener('canplay',ok);
v.addEventListener('error',bad);
timer=setTimeout(bad,12000);
v.src=url;
try{v.load();}catch(e){}
return 'start';
}catch(e){return 'err';}
}
var SFX_RE=/(?:^|[\s_\-\/])(sfx|chime|beep|click[-_]?sound|notification|ping|tick|pop|ding|ui[-_]?sound|hover[-_]?sound|button[-_]?sound|alert[-_]?tone)(?:$|[\s_\-.\/])/i;
function isRelevantAudioEl(el){
try{
if(!el)return false;
if(el.muted||el.volume<0.01)return false;
if(el.getAttribute&&(el.getAttribute('aria-hidden')==='true'||el.getAttribute('role')==='presentation'||el.getAttribute('role')==='none'))return false;
if(el.tagName==='VIDEO'){
if(isYoutubeBrowseFeed()||isDecorativeVid(el))return false;
}
var cid=String(el.className||'')+' '+String(el.id||'')+' '+String(el.currentSrc||el.src||'');
if(SFX_RE.test(cid))return false;
if(typeof el.webkitAudioDecodedByteCount==='number'&&el.currentTime>1.5&&el.webkitAudioDecodedByteCount===0)return false;
var dur=el.duration;
if(isFinite(dur)&&dur>0&&dur<5.0&&!el.__axUserEngaged)return false;
return true;
}catch(e){return false;}
}
window.__axIsRelevantAudio=isRelevantAudioEl;
function allAudioCands(){
var out=[],i;
for(i=0;i<mediaEls.length;i++){if(mediaEls[i])out.push(mediaEls[i]);}
try{
var as=document.getElementsByTagName('audio');
for(i=0;i<as.length;i++){if(out.indexOf(as[i])<0)out.push(as[i]);}
var vs=document.getElementsByTagName('video');
for(i=0;i<vs.length;i++){
var vv=vs[i];
if((!vv.videoWidth||!vv.videoHeight||area(vv)<9600)&&!isDecorativeVid(vv)&&!isYoutubeBrowseFeed()&&out.indexOf(vv)<0)out.push(vv);
}
}catch(e){}
return out;
}
function playingAudioEl(){
var list=allAudioCands();
for(var i=list.length-1;i>=0;i--){
var el=list[i];
try{
if(!el||el.paused||el.ended)continue;
if(isRealVideoEl(el))continue;
if(!isRelevantAudioEl(el))continue;
if(el.readyState<2&&el.currentTime<=0)continue;
return el;
}catch(e){}
}
return null;
}
function domAudioState(){
try{
var sp=document.querySelector('button[data-testid="control-button-playpause"],button[data-testid="play-button"]');
if(sp){
var lbl=(sp.getAttribute('aria-label')||'').toLowerCase();
if(lbl.indexOf('pause')>=0)return 1;
if(lbl.indexOf('play')>=0)return 2;
}
var sc=document.querySelector('.playControl');
if(sc&&sc.classList){
if(sc.classList.contains('playing'))return 1;
return 2;
}
}catch(e){}
return 0;
}
var BAD_NEXT_RE=/(next\s*(page|slide|photo|image|img|step|month|year|day|result|comment|card|section|tab|article|post|item\s*in\s*carousel)|carousel)/i;
var BAD_PREV_RE=/(prev(ious)?\s*(page|slide|photo|image|img|step|month|year|day|result|comment|card|section|tab|article|post)|carousel)/i;
var KNOWN_CTRL_RE=/(ytp-next|ytp-prev|control-button-skip|skipcontrol|next-button|previous-button|navigation-button-down|navigation-button-up|player_next|player_prev|vjs-next|jw-icon-next)/i;
function isBtnEnabled(el,badRe){
try{
if(!el||el.disabled||el.getAttribute('aria-disabled')==='true'||el.hasAttribute('disabled'))return false;
var lbl=(el.getAttribute('aria-label')||'')+' '+(el.getAttribute('title')||'')+' '+(el.textContent||'').slice(0,32);
if(badRe&&badRe.test(lbl))return false;
var tag=(el.className&&typeof el.className==='string'?el.className:'')+' '+(el.getAttribute('data-testid')||'')+' '+(el.id||'');
if(KNOWN_CTRL_RE.test(tag))return true;
if(el.closest&&el.closest('[hidden]'))return false;
var cs=getComputedStyle(el);
if(cs&&cs.display==='none')return false;
return true;
}catch(e){return false;}
}
function qDeepCtrl(sels,badRe,root,depth){
if(!root||depth>4)return null;
for(var i=0;i<sels.length;i++){
try{
var list=root.querySelectorAll?root.querySelectorAll(sels[i]):[];
for(var j=0;j<list.length;j++){if(isBtnEnabled(list[j],badRe))return list[j];}
}catch(e){}
}
try{
var all=root.querySelectorAll?root.querySelectorAll('*'):[];
var lim=Math.min(all.length,260);
for(var k=0;k<lim;k++){
if(all[k].shadowRoot){
var hit=qDeepCtrl(sels,badRe,all[k].shadowRoot,depth+1);
if(hit)return hit;
}
}
}catch(e){}
return null;
}
var NEXT_SELS=[
'button[data-testid="control-button-skip-forward"]',
'ytmusic-player-bar .next-button',
'tp-yt-paper-icon-button.next-button',
'.skipControl__next',
'.ytp-next-button',
'a.ytp-next-button',
'button.player-control-next-icon',
'#navigation-button-down button',
'#player_next',
'.c-player__next',
'[data-testid="next_track_button"]',
'[data-test="next"]',
'[data-uia="control-next"]',
'.nextbutton',
'.vjs-next-button',
'.jw-icon-next',
'.next-episode',
'.ep-next',
'button[aria-label*="Next video" i]',
'button[aria-label*="Next track" i]',
'button[aria-label*="Next episode" i]',
'button[aria-label*="Next song" i]',
'button[aria-label*="Skip forward" i]',
'button[aria-label*="Skip to next" i]',
'button[aria-label*="Next" i]',
'button[title*="Next" i]',
'a[aria-label*="Next" i]',
'[role="button"][aria-label*="Next" i]'
];
var PREV_SELS=[
'button[data-testid="control-button-skip-back"]',
'ytmusic-player-bar .previous-button',
'tp-yt-paper-icon-button.previous-button',
'.skipControl__previous',
'.ytp-prev-button',
'a.ytp-prev-button',
'button.player-control-previous-icon',
'#navigation-button-up button',
'#player_prev',
'.c-player__prev',
'[data-testid="previous_track_button"]',
'[data-test="previous"]',
'.prevbutton',
'button[aria-label*="Previous video" i]',
'button[aria-label*="Previous track" i]',
'button[aria-label*="Previous" i]',
'button[aria-label*="Skip back" i]',
'button[title*="Previous" i]'
];
function isSpotifyHost(){
try{return (location.hostname||'').toLowerCase().indexOf('spotify.com')>=0;}catch(e){return false;}
}
function spotifyPlayerBar(){
try{
var b=document.querySelector('[data-testid="now-playing-bar"],[data-testid="now-playing-widget"],footer[data-testid="now-playing-bar"],footer');
if(b)return b;
var pp=document.querySelector('button[data-testid="control-button-playpause"],button[data-testid="play-button"]');
var p=pp;
for(var i=0;i<5&&p&&p.parentElement;i++){
p=p.parentElement;
if(p.querySelectorAll&&p.querySelectorAll('button').length>=3)return p;
}
return pp?pp.parentElement:null;
}catch(e){return null;}
}
function spotifySkipBtn(forward){
try{
var sels=forward?[
'button[data-testid="control-button-skip-forward"]',
'button[data-testid="skip-forward-button"]',
'[data-testid="player-controls"] button[aria-label*="Next" i]',
'[data-testid="player-controls"] button[aria-label*="Forward" i]',
'[data-testid="player-controls"] button[aria-label*="Skip" i]',
'footer button[aria-label*="Next" i]',
'footer button[aria-label*="Forward" i]'
]:[
'button[data-testid="control-button-skip-back"]',
'button[data-testid="skip-back-button"]',
'[data-testid="player-controls"] button[aria-label*="Previous" i]',
'[data-testid="player-controls"] button[aria-label*="Back" i]',
'footer button[aria-label*="Previous" i]'
];
for(var i=0;i<sels.length;i++){
var el=document.querySelector(sels[i]);
if(el&&!el.disabled&&el.getAttribute('aria-disabled')!=='true')return el;
}
var pp=document.querySelector('button[data-testid="control-button-playpause"],[data-testid="player-controls"] button[aria-label*="Pause" i],[data-testid="player-controls"] button[aria-label*="Play" i]');
if(pp){
var ctrls=pp.closest?pp.closest('[data-testid="player-controls"],.player-controls__buttons,[data-testid="now-playing-bar"],footer'):pp.parentElement;
if(ctrls){
var btns=Array.prototype.slice.call(ctrls.querySelectorAll('button'));
var idx=btns.indexOf(pp);
if(idx>=0){
var cand=forward?btns[idx+1]:btns[idx-1];
if(cand&&!cand.disabled&&cand.getAttribute('aria-disabled')!=='true')return cand;
}
}
}
}catch(e){}
return null;
}
function spotifyPlayNextRow(){
try{
var rows=Array.prototype.slice.call(document.querySelectorAll('[data-testid="tracklist-row"]'));
if(rows.length<2)return false;
var curIdx=-1;
var curTitle=(readMediaMeta().t||'').toLowerCase();
for(var i=0;i<rows.length;i++){
var r=rows[i];
var btn=r.querySelector('button[aria-label*="Pause" i],img[src*="equaliser"]');
if(btn){curIdx=i;break;}
}
if(curIdx<0&&curTitle){
for(var j=0;j<rows.length;j++){
var tEl=rows[j].querySelector('a[href*="/track/"],[dir="auto"]');
var tx=tEl?(tEl.textContent||'').trim().toLowerCase():'';
if(tx&&tx===curTitle){curIdx=j;break;}
}
}
if(curIdx>=0&&curIdx+1<rows.length){
var nextRow=rows[curIdx+1];
var playBtn=nextRow.querySelector('button[data-testid="play-button"],button[aria-label*="Play" i],button');
if(playBtn){playBtn.click();return true;}
nextRow.dispatchEvent(new MouseEvent('dblclick',{bubbles:true,cancelable:true,view:window}));
return true;
}
}catch(e){}
return false;
}
function nextTrackBtn(){
if(isSpotifyHost()){var sb=spotifySkipBtn(true);if(sb)return sb;}
return qDeepCtrl(NEXT_SELS,BAD_NEXT_RE,document,0);
}
function prevTrackBtn(){
if(isSpotifyHost()){var sb=spotifySkipBtn(false);if(sb)return sb;}
return qDeepCtrl(PREV_SELS,BAD_PREV_RE,document,0);
}
function isShortsLike(){
var h=location.hostname.toLowerCase(),p=location.pathname.toLowerCase();
return (h.indexOf('youtube.com')>=0&&p.indexOf('/shorts')===0)||(h.indexOf('tiktok.com')>=0&&p.indexOf('/video/')>=0);
}
function findNextLink(){
try{
var curHref=location.href,curVid='';
try{curVid=new URL(curHref).searchParams.get('v')||'';}catch(e){}
if(location.hostname.indexOf('youtube.com')>=0){
var plCur=document.querySelector('ytd-playlist-panel-video-renderer[selected]');
if(plCur&&plCur.nextElementSibling){
var plA=plCur.nextElementSibling.querySelector('a[href*="/watch?v="]');
if(plA)return plA;
}
var ytSels=[
'ytm-autoplay-bar a[href*="/watch?v="]',
'ytm-video-with-context-renderer a[href*="/watch?v="]',
'ytm-compact-video-renderer a[href*="/watch?v="]',
'a.compact-media-item-image[href*="/watch?v="]',
'ytd-compact-video-renderer a#thumbnail[href*="/watch?v="]',
'yt-lockup-view-model a[href*="/watch?v="]',
'a[href*="/watch?v="]'
];
for(var i=0;i<ytSels.length;i++){
var list=document.querySelectorAll(ytSels[i]);
for(var j=0;j<list.length;j++){
var a=list[j],hr=a.getAttribute('href')||'';
if(hr&&hr.indexOf('/watch?v=')>=0&&(!curVid||hr.indexOf('v='+curVid)<0))return a;
}
}
}
var relN=document.querySelector('a[rel="next"][href]');
if(relN&&isBtnEnabled(relN,BAD_NEXT_RE))return relN;
var act=document.querySelector('li.active,li.playing,.ep-item.active,.episode.active,[aria-current="true"],[aria-current="page"]');
if(act&&act.nextElementSibling){
var sibA=act.nextElementSibling.tagName==='A'?act.nextElementSibling:act.nextElementSibling.querySelector('a[href],button');
if(sibA&&isBtnEnabled(sibA,BAD_NEXT_RE))return sibA;
}
var txtNodes=document.querySelectorAll('a[href],button');
var lim=Math.min(txtNodes.length,180);
for(var k=0;k<lim;k++){
var n=txtNodes[k],tx=(n.textContent||'').trim();
if(tx.length>=4&&tx.length<=24&&/^(next\s*(episode|ep\.?|video|track|song)|up\s*next)$/i.test(tx)&&isBtnEnabled(n,BAD_NEXT_RE))return n;
}
}catch(e){}
return null;
}
function hasNextTrack(){
try{
if(typeof msHandlers.nexttrack==='function')return true;
if(window.MusicKit&&MusicKit.getInstance&&MusicKit.getInstance().skipToNextItem)return true;

if(isShortsLike())return true;
var mp=ytp();
if(mp&&typeof mp.nextVideo==='function')return true;
if(nextTrackBtn())return true;
if(findNextLink())return true;
}catch(e){}
return false;
}
function normArtUrl(u){
if(!u)return '';
var s=String(u).trim();
if(s.indexOf('//')===0)s='https:'+s;
return s.indexOf('http')===0?s:'';
}
function pickArtwork(list){
if(!list||!list.length)return '';
var best='',bestSz=-1;
for(var i=0;i<list.length;i++){
var a=list[i];if(!a||!a.src)continue;
var nu=normArtUrl(a.src);if(!nu)continue;
var sz=0;
if(a.sizes){var p=String(a.sizes).split('x');sz=parseInt(p[0],10)||0;}
if(sz>=bestSz){bestSz=sz;best=nu;}
}
return best;
}
function imgUrlOf(im){
if(!im)return '';
try{
if(im.tagName==='IMG'){
var u=normArtUrl(im.currentSrc||im.src||'');
if(u)return u;
var ss=im.getAttribute&&im.getAttribute('srcset');
if(ss){
var parts=ss.split(',');
for(var i=parts.length-1;i>=0;i--){
var tok=parts[i].trim().split(/\s+/)[0];
var nu=normArtUrl(tok);
if(nu)return nu;
}
}
}else if(im.style&&im.style.backgroundImage){
var mBg=im.style.backgroundImage.match(/url\(["']?([^"')]+)["']?\)/);
if(mBg)return normArtUrl(mBg[1]);
}
}catch(e){}
return '';
}
function parseSpotifyDocTitle(){
try{
var dt=(document.title||'').trim();
var seps=[' \u2022 ',' \u00B7 ',' \u2013 ',' \u2014 '];
for(var i=0;i<seps.length;i++){
var sepIdx=dt.indexOf(seps[i]);
if(sepIdx>0){
var p1=dt.slice(0,sepIdx).trim();
var p2=dt.slice(sepIdx+seps[i].length).replace(/\s*[-|]\s*Spotify.*$/i,'').trim();
if(p1&&!/^spotify/i.test(p1)){
return {t:p1,ar:(p2&&!/^spotify/i.test(p2))?p2:''};
}
}
}
}catch(e){}
return {t:'',ar:''};
}
function readSpotifyDomMeta(){
var dt='',da='',dart='';
try{
var npw=document.querySelector('[data-testid="now-playing-widget"],[aria-label^="Now playing:" i]');
if(npw){
var al=(npw.getAttribute('aria-label')||'').trim();
var mNp=al.match(/^now playing:\s*(.+?)\s+by\s+(.+)$/i);
if(mNp){dt=mNp[1].trim();da=mNp[2].trim();}
}
var bar=npw||spotifyPlayerBar();
if(bar){
if(!dt){
var tEl=bar.querySelector('[data-testid="context-item-link"],[data-testid="context-item-info-title"] a,[data-testid="context-item-info-title"],a[href*="/track/"],a[href*="/episode/"]');
if(tEl)dt=(tEl.textContent||'').trim();
}
if(!da){
var aEl=bar.querySelector('[data-testid="context-item-info-subtitles"],[data-testid="context-item-info-artist"],a[href*="/artist/"]');
if(aEl)da=(aEl.textContent||'').trim();
}
var im=bar.querySelector('img[data-testid="cover-art-image"],img[src*="i.scdn.co/image/"],img[src*="scdn.co"]');
if(im)dart=imgUrlOf(im);
}
if(!dart){
var im2=document.querySelector('[data-testid="now-playing-bar"] img[data-testid="cover-art-image"],[data-testid="now-playing-bar"] img[src*="scdn.co"],footer[data-testid="now-playing-bar"] img[src*="scdn.co"]');
if(im2)dart=imgUrlOf(im2);
}
if(!dt||!dart){
var rows=document.querySelectorAll('[data-testid="tracklist-row"]');
for(var i=0;i<rows.length;i++){
var r=rows[i];
var isPlayRow=!!r.querySelector('button[aria-label*="Pause" i],img[src*="equaliser"]');
if(isPlayRow){
if(!dt){
var rt=r.querySelector('a[href*="/track/"],[dir="auto"]');
if(rt)dt=(rt.textContent||'').trim();
}
if(!da){
var ra=r.querySelector('a[href*="/artist/"]');
if(ra)da=(ra.textContent||'').trim();
}
if(!dart){
var ri=r.querySelector('img[src*="scdn.co"]');
if(ri)dart=imgUrlOf(ri);
}
break;
}
}
}
}catch(e){}
return {t:dt,ar:da,art:dart};
}
function readMediaMeta(){
var t='',ar='',art='';
var now=Date.now();
var isSp=isSpotifyHost();
var msT='',msAr='',msArt='';
try{
var md=navigator.mediaSession&&navigator.mediaSession.metadata;
if(md){
msT=(md.title||'').trim();
msAr=(md.artist||md.album||'').trim();
msArt=pickArtwork(md.artwork);
}
}catch(e){}
if(msT&&msT!==spRawMsT){spRawMsT=msT;spRawMsAt=now;}
if(lastCreatedMeta&&(!msT||lastCreatedMetaAt>spRawMsAt)){
if(lastCreatedMeta.title)msT=lastCreatedMeta.title;
if(lastCreatedMeta.artist)msAr=lastCreatedMeta.artist;
var cArt=pickArtwork(lastCreatedMeta.artwork);
if(cArt)msArt=cArt;
}else if(lastCreatedMeta&&!msArt){
var cArt2=pickArtwork(lastCreatedMeta.artwork);
if(cArt2&&(!msT||!lastCreatedMeta.title||lastCreatedMeta.title===msT))msArt=cArt2;
}
if(msT&&msT!==spMsT){spMsT=msT;spMsAt=now;}
if(msArt&&msArt!==spMsArt){spMsArt=msArt;spMsArtAt=now;}
if(isSp){
var dm=readSpotifyDomMeta();
var docm=parseSpotifyDocTitle();
if(dm.t&&dm.t!==spDomT){spDomT=dm.t;spDomAt=now;}
if(dm.art&&dm.art!==spDomArt){spDomArt=dm.art;spDomArtAt=now;}
if(docm.t&&docm.t!==spDocT){spDocT=docm.t;spDocAt=now;}
var bestT='',bestAr='',bestArt='',bestAt=-1;
if(spNetT&&spNetAt>=bestAt){bestT=spNetT;bestAr=spNetAr;bestArt=spNetArt;bestAt=spNetAt;}
if(msT&&spMsAt>bestAt){bestT=msT;bestAr=msAr;bestArt=msArt;bestAt=spMsAt;}
if(dm.t&&spDomAt>bestAt){bestT=dm.t;bestAr=dm.ar;bestArt=dm.art;bestAt=spDomAt;}
if(docm.t&&spDocAt>bestAt){bestT=docm.t;bestAr=docm.ar;bestAt=spDocAt;}
t=bestT||spNetT||msT||dm.t||docm.t;
ar=bestAr||spNetAr||msAr||dm.ar||docm.ar;
var artBestAt=-1;
if(spNetArt&&spNetAt>=artBestAt){art=spNetArt;artBestAt=spNetAt;}
if(msArt&&spMsArtAt>artBestAt){art=msArt;artBestAt=spMsArtAt;}
if(dm.art&&spDomArtAt>artBestAt){art=dm.art;artBestAt=spDomArtAt;}
if(!art)art=bestArt||spNetArt||msArt||dm.art;
return {t:t.slice(0,120),ar:ar.slice(0,80),art:art.slice(0,512)};
}
t=msT;ar=msAr;art=msArt;
if(!t){
try{
var stEl=document.querySelector('ytmusic-player-bar .title,.playbackSoundBadge__titleLink span:last-child,[data-testid="context-item-link"]');
if(stEl)t=(stEl.textContent||'').trim();
}catch(e){}
}
if(!ar){
try{
var saEl=document.querySelector('ytmusic-player-bar .byline a,.playbackSoundBadge__lightLink,[data-testid="context-item-info-artist"]');
if(saEl)ar=(saEl.textContent||'').trim();
}catch(e){}
}
if(!art){
try{
var im=document.querySelector('ytmusic-player-bar img.image,.playbackSoundBadge__avatar span[style],img[data-testid="cover-art-image"]');
if(im)art=imgUrlOf(im);
}catch(e){}
}
return {t:t.slice(0,120),ar:ar.slice(0,80),art:art.slice(0,512)};
}
function ownAudioState(){
var el=playingAudioEl();
var s=0;
var now=Date.now();
var skipping=skipLoadUntil&&now<skipLoadUntil&&!audioUserPaused;
var skipReadyAge=(now-skipAt)>=850;
if(el){
lastAudio=el;
if(el.readyState<3){
if(skipping)skipSawLoad=true;
s=3;
}else if(skipping&&skipBefore&&!skipSawLoad&&!skipReadyAge&&!didAdvance(skipBefore)){
s=3;
}else{
if(skipping)skipLoadUntil=0;
s=1;
}
}else{
var ms='';
try{ms=navigator.mediaSession?navigator.mediaSession.playbackState:'';}catch(e){}
var ds=domAudioState();
if(ms==='playing'||ds===1){
if(skipping&&skipBefore&&!skipSawLoad&&!skipReadyAge&&!didAdvance(skipBefore)){s=3;}
else{if(skipping)skipLoadUntil=0;s=1;}
}else if(skipping){
skipSawLoad=true;
s=3;
}else if(ms==='paused'||ds===2||(lastAudio&&lastAudio.paused&&!lastAudio.ended)){
s=2;
}
}
var hasNext=hasNextTrack();
var m=readMediaMeta();
var ad=(el&&isFinite(el.duration)&&el.duration>0)?Math.round(el.duration):0;
return {s:s,n:hasNext,t:m.t,ar:m.ar,art:m.art,d:ad};
}
function reportAudio(force){
try{
var o=ownAudioState();
if(!isTop){
if(o.s>0||o.t){
try{window.parent.postMessage({lq:1,t:'ast',s:o.s,n:o.n,title:o.t,ar:o.ar,art:o.art,d:o.d||0},'*');}catch(e){}
}
return;
}
if(o.s===0&&kidAst&&Date.now()-kidAstAt<6000&&kidAst.s>0){
o={s:kidAst.s,n:!!kidAst.n,t:kidAst.title||o.t,ar:kidAst.ar||o.ar,art:kidAst.art||o.art,d:kidAst.d||0};
}
var k=o.s+'|'+(o.n?1:0)+'|'+o.t+'|'+o.ar+'|'+o.art+'|'+(o.d>0?(o.d<4?1:2):0);
if(force||k!==asig){
asig=k;
if(window.AurexMedia&&window.AurexMedia.astate){
window.AurexMedia.astate(o.s,!!o.n,o.t||'',o.ar||'',o.art||'',o.d||0);
}
}
}catch(e){}
}
function hasAudio(){return ownAudioState().s>0;}
function clickAudioPlayPause(want){
var sels=want?[
'button[data-testid="control-button-playpause"][aria-label*="Play" i]',
'button[data-testid="play-button"][aria-label*="Play" i]',
'button[data-testid="control-button-playpause"]',
'ytmusic-player-bar #play-pause-button',
'.playControl:not(.playing)',
'button[aria-label*="Play" i]:not([disabled])'
]:[
'button[data-testid="control-button-playpause"][aria-label*="Pause" i]',
'button[data-testid="play-button"][aria-label*="Pause" i]',
'button[data-testid="control-button-playpause"]',
'ytmusic-player-bar #play-pause-button',
'.playControl.playing',
'button[aria-label*="Pause" i]:not([disabled])'
];
for(var i=0;i<sels.length;i++){
try{var b=document.querySelector(sels[i]);if(b){b.click();return true;}}catch(e){}
}
return false;
}
function setAudioPlay(want){
audioUserPaused=!want;if(!want){skipLoadUntil=0;window.__aurexExplicitPauseUntil=Date.now()+1400;}else{window.__aurexExplicitPauseUntil=0;}
var el=playingAudioEl()||(lastAudio&&!lastAudio.ended?lastAudio:null);
var acted=false;
if(el){
if(want)doPlay(el);else doPause(el);
acted=true;
}
var h=msHandlers[want?'play':'pause'];
if(typeof h==='function'){
try{h({action:want?'play':'pause'});acted=true;}catch(e){}
}
if(!acted&&(want||ownAudioState().s===1)){clickAudioPlayPause(want);}
setTimeout(function(){
var curS=ownAudioState().s;
if((want&&curS!==1)||(!want&&curS===1)){clickAudioPlayPause(want);}
reportAudio();
},220);
setTimeout(reportAudio,650);
}
function toggleAudio(){setAudioPlay(ownAudioState().s!==1);}
var nextSeq=0;
function mediaSnap(){
"""
private val PIP_JS_P4 = """var v=cur(),a=playingAudioEl()||lastAudio,m=v||a;
var mm=readMediaMeta();
return {
href:location.href,
src:(m&&(m.currentSrc||m.src))||'',
title:mm.t||document.title||'',
art:mm.art||'',
dur:(m&&isFinite(m.duration)&&m.duration>0)?Math.round(m.duration):0,
time:(m&&isFinite(m.currentTime))?m.currentTime:-1
};
}
function didAdvance(b){
if(!b)return true;
var n=mediaSnap();
if(n.href!==b.href)return true;
if(b.src&&n.src&&n.src!==b.src)return true;
if(b.title&&n.title&&n.title!==b.title)return true;
if(b.art&&n.art&&n.art!==b.art)return true;
if(b.dur>0&&n.dur>0&&Math.abs(n.dur-b.dur)>=2)return true;
if(b.time>2.0&&n.time>=0&&n.time<b.time-1.5)return true;
return false;
}
function fireClick(el){
if(!el)return false;
try{
el.click();
return true;
}catch(e){
try{el.dispatchEvent(new MouseEvent('click',{bubbles:true,cancelable:true,view:window}));return true;}catch(e2){return false;}
}
}
function fireKey(key,code,keyCode,shift,ctrl){
try{
var target=document.activeElement||document.body||document;
var opts={key:key,code:code,keyCode:keyCode,which:keyCode,shiftKey:!!shift,ctrlKey:!!ctrl,bubbles:true,cancelable:true};
target.dispatchEvent(new KeyboardEvent('keydown',opts));
target.dispatchEvent(new KeyboardEvent('keyup',opts));
if(ctrl){
document.dispatchEvent(new KeyboardEvent('keydown',opts));
window.dispatchEvent(new KeyboardEvent('keydown',opts));
}
return true;
}catch(e){return false;}
}
function settleAfterSkip(seq){
[160,420,850,1450,2400].forEach(function(ms){
setTimeout(function(){
if(seq!==nextSeq)return;
try{
if(pipOn){
enforce();
var nv=playingVideo();
if(nv&&nv!==vid)retarget(nv);
}
if(!userPaused&&!window.__aurexExplicitUserPause){
var v=cur();
if(v&&v.paused&&!v.ended&&v.readyState>=2){
var mp=ytp();
allow=true;try{if(mp&&mp.playVideo)mp.playVideo();}catch(e){}allow=false;
doPlay(v);
}
var a=playingAudioEl()||lastAudio;
if(a&&a.paused&&!a.ended&&a.readyState>=2&&!audioUserPaused){doPlay(a);}
}
if(pipOn&&ms===850)revive();
report();
reportAudio(true);
window.__aurexReport&&window.__aurexReport();
}catch(e){}
},ms);
});
}
function nextTrack(){
if(fwd('nextTrack'))return true;
var seq=++nextSeq;
armTransition(6000);
userPaused=false;
audioUserPaused=false;
var before=mediaSnap();
skipBefore=before;
skipAt=Date.now();
skipSawLoad=false;
skipLoadUntil=skipAt+4500;
report();
reportAudio(true);
var usedMs=false,usedMp=false,usedBtn=false,usedLink=false;
if(isSpotifyHost()){
var spB=spotifySkipBtn(true);
if(spB&&fireClick(spB)){usedBtn=true;}
else if(typeof msHandlers.nexttrack==='function'){try{msHandlers.nexttrack({action:'nexttrack'});usedMs=true;}catch(e){}}
else{fireKey('ArrowRight','ArrowRight',39,false,true);}
}else if(isShortsLike()){
var sb=qDeepCtrl(['#navigation-button-down button','button[aria-label*="Next video" i]'],BAD_NEXT_RE,document,0);
if(sb&&fireClick(sb)){usedBtn=true;}
else{fireKey('ArrowDown','ArrowDown',40,false);}
}else if(window.MusicKit&&MusicKit.getInstance&&MusicKit.getInstance().skipToNextItem){
try{MusicKit.getInstance().skipToNextItem();usedMs=true;}catch(e){}
}else if(typeof msHandlers.nexttrack==='function'){
try{msHandlers.nexttrack({action:'nexttrack'});usedMs=true;}catch(e){}
}else{
var mp=ytp();
var plLen=0;
try{if(mp&&mp.getPlaylist){var pl=mp.getPlaylist();if(pl&&pl.length)plLen=pl.length;}}catch(e){}
var ytNextA=document.querySelector('a.ytp-next-button[href*="/watch?v="],.ytp-next-button[href*="/watch?v="]');
if(mp&&typeof mp.nextVideo==='function'&&plLen>1){
try{mp.nextVideo();usedMp=true;}catch(e){}
}else if(ytNextA&&fireClick(ytNextA)){
usedBtn=true;
}else{
var b0=nextTrackBtn();
var isYtMobileNoHref=b0&&location.hostname.indexOf('youtube.com')>=0&&!b0.getAttribute('href')&&plLen<=1;
if(b0&&!isYtMobileNoHref&&fireClick(b0)){usedBtn=true;}
else{
var l0=findNextLink();
if(l0&&fireClick(l0)){usedLink=true;}
else if(mp&&typeof mp.nextVideo==='function'){try{mp.nextVideo();usedMp=true;}catch(e){}}
else if(b0&&fireClick(b0)){usedBtn=true;}
}
}
}
setTimeout(function(){
if(seq!==nextSeq)return;
if(!didAdvance(before)){
var moved=false;
if(!usedBtn){
var b1=nextTrackBtn();
if(b1&&fireClick(b1)){usedBtn=true;moved=true;}
}
if(!moved&&!usedMp){
var mp1=ytp();
if(mp1&&typeof mp1.nextVideo==='function'){try{mp1.nextVideo();usedMp=true;moved=true;}catch(e){}}
}
if(!moved&&!usedLink){
var l1=findNextLink();
if(l1&&fireClick(l1)){usedLink=true;moved=true;}
}
if(!moved&&isSpotifyHost()){
if(!usedMs&&typeof msHandlers.nexttrack==='function'){try{msHandlers.nexttrack({action:'nexttrack'});usedMs=true;moved=true;}catch(e){}}
if(!moved){fireKey('ArrowRight','ArrowRight',39,false,true);moved=true;}
}
if(!moved&&location.hostname.indexOf('youtube.com')>=0){
fireKey('N','KeyN',78,true);
}
}
setTimeout(function(){
if(seq!==nextSeq)return;
if(!didAdvance(before)){
if(isSpotifyHost()){spotifyPlayNextRow();}
else if(!usedLink){var l2=findNextLink();if(l2){fireClick(l2);}}
}
report();reportAudio(true);
try{window.__aurexReport&&window.__aurexReport();}catch(e){}
},220);
},160);
settleAfterSkip(seq);
return true;
}
function prevTrack(){
if(fwd('prevTrack'))return true;
armTransition(4500);
userPaused=false;
audioUserPaused=false;
var v=cur(),a=playingAudioEl()||lastAudio,m=v||a;
var mp=ytp();
var t=(mp&&mp.getCurrentTime)?mp.getCurrentTime():(m&&isFinite(m.currentTime)?m.currentTime:0);
if(t>3.5){
try{if(mp&&mp.seekTo)mp.seekTo(0,true);else if(m)m.currentTime=0;}catch(e){}
setTimeout(function(){report();reportAudio();},200);
return true;
}
if(isShortsLike()){
var upb=qDeepCtrl(['#navigation-button-up button','button[aria-label*="Previous" i]'],BAD_PREV_RE,document,0);
if(upb&&fireClick(upb)){settleAfterSkip(++nextSeq);return true;}
fireKey('ArrowUp','ArrowUp',38,false);settleAfterSkip(++nextSeq);return true;
}
if(window.MusicKit&&MusicKit.getInstance&&MusicKit.getInstance().skipToPreviousItem){
try{MusicKit.getInstance().skipToPreviousItem();settleAfterSkip(++nextSeq);return true;}catch(e){}
}
if(typeof msHandlers.previoustrack==='function'){
try{msHandlers.previoustrack({action:'previoustrack'});settleAfterSkip(++nextSeq);return true;}catch(e){}
}
if(mp&&typeof mp.previousVideo==='function'){
try{mp.previousVideo();settleAfterSkip(++nextSeq);return true;}catch(e){}
}
var pb=prevTrackBtn();
if(pb&&fireClick(pb)){settleAfterSkip(++nextSeq);return true;}
try{if(mp&&mp.seekTo)mp.seekTo(0,true);else if(m)m.currentTime=0;}catch(e){}
setTimeout(function(){report();reportAudio();},200);
return true;
}
function enterAudio(){
audioPipOn=true;
audioUserPaused=false;
try{
Object.defineProperty(document,'hidden',{configurable:true,get:function(){return false;}});
Object.defineProperty(document,'visibilityState',{configurable:true,get:function(){return 'visible';}});
}catch(e){}
var el=playingAudioEl()||lastAudio;
if(el&&el.paused&&!el.ended)doPlay(el);
reportAudio();
return true;
}
function exitAudio(shouldPause){
audioPipOn=false;
try{delete document.hidden;delete document.visibilityState;}catch(e){}
if(shouldPause)setAudioPlay(false);
setTimeout(reportAudio,140);
}
(function audioPollLoop(){
var nextMs=5000;
try{
var hasMedia=audioPipOn||pipOn||!!lastAudio||mediaEls.length>0||(navigator.mediaSession&&navigator.mediaSession.playbackState==='playing')||document.getElementsByTagName('audio').length>0||document.getElementsByTagName('video').length>0;
if(document.hidden&&!audioPipOn&&!pipOn){
nextMs=8000;
}else if(hasMedia){
reportAudio();
nextMs=(audioPipOn||pipOn||!!playingAudioEl()||(navigator.mediaSession&&navigator.mediaSession.playbackState==='playing'))?1000:2500;
}
}catch(e){}
setTimeout(audioPollLoop,nextMs);
})();
var ytAudioObjs=[],ytAudioMeta=[],ytAudSwTok=0;
function ytTrackInfo(t){
 try{
  if(!t||typeof t!=='object')return null;
  var name='',id='',isDef=false;
  if(typeof t.name==='string'&&t.name)name=t.name;
  if(typeof t.displayName==='string'&&t.displayName)name=t.displayName;
  if(typeof t.id==='string'&&t.id)id=t.id;
  if(t.isDefault===true)isDef=true;
  if(!name){
   for(var k in t){
    try{
     var v=t[k];
     if(v&&typeof v==='object'){
      if(typeof v.name==='string'&&v.name){name=v.name;if(typeof v.id==='string'&&v.id)id=id||v.id;if(v.isDefault===true)isDef=true;break;}
      if(typeof v.displayName==='string'&&v.displayName){name=v.displayName;if(typeof v.id==='string'&&v.id)id=id||v.id;break;}
     }
    }catch(e){}
   }
  }
  if(!name&&typeof t.getLanguageName==='function'){try{name=String(t.getLanguageName()||'');}catch(e){}}
  if(!name&&typeof t.toString==='function'){try{var ts=String(t.toString());if(ts&&ts!=='[object Object]')name=ts;}catch(e){}}
  return name?{n:name,id:id||name,d:isDef}:null;
 }catch(e){return null;}
}
function audioTracks(){
 try{
  var y=ytp();
  if(!y||typeof y.getAvailableAudioTracks!=='function')return '';
  var raw=y.getAvailableAudioTracks();
  if(!raw||raw.length<2){ytAudioObjs=[];ytAudioMeta=[];return '';}
  var curObj=(typeof y.getAudioTrack==='function')?y.getAudioTrack():null;
  var curInfo=ytTrackInfo(curObj);
  var list=[],objs=[],meta=[],curIdx=0;
  for(var i=0;i<raw.length;i++){
   var info=ytTrackInfo(raw[i]);
   if(!info)continue;
   var idx=list.length;
   objs.push(raw[i]);
   meta.push(info);
   list.push({i:idx,n:info.n});
   if(curInfo&&(info.id===curInfo.id||info.n===curInfo.n)){curIdx=idx;}
  }
  ytAudioObjs=objs;
  ytAudioMeta=meta;
  if(list.length<2)return '';
  return JSON.stringify({l:list,c:curIdx});
 }catch(e){return '';}
}
function setAudioTrack(idx){
 try{
  var i=parseInt(idx,10);
  var y=ytp();
  if(!y||typeof y.setAudioTrack!=='function')return;
  var wantMeta=ytAudioMeta[i]||null;
  var t=null;
  // Always grab a fresh track instance from YouTube's live player so stale objects never trigger a reload
  if(typeof y.getAvailableAudioTracks==='function'){
   var fresh=y.getAvailableAudioTracks()||[];
   if(wantMeta){
    for(var j=0;j<fresh.length;j++){
     var fi=ytTrackInfo(fresh[j]);
     if(fi&&(fi.id===wantMeta.id||fi.n===wantMeta.n)){t=fresh[j];break;}
    }
   }
   if(!t&&fresh[i])t=fresh[i];
  }
  if(!t)t=ytAudioObjs[i];
  if(!t)return;
  // Skip if already on the requested audio track
  try{
   var curObj=y.getAudioTrack&&y.getAudioTrack();
   var curI=ytTrackInfo(curObj),tI=ytTrackInfo(t);
   if(curI&&tI&&(curI.id===tI.id||curI.n===tI.n))return;
  }catch(e){}
  var v=cur();
  var savedT=0;
  try{if(y.getCurrentTime&&!isAd(y)){var ct=y.getCurrentTime();if(isFinite(ct)&&ct>0)savedT=ct;}}catch(e){}
  if(!(savedT>0)&&v&&isFinite(v.currentTime)&&v.currentTime>0)savedT=v.currentTime;
  var wasPlaying=v?(!v.paused&&!v.ended):true;
  var tok=++ytAudSwTok;
  // Guard PIP_JS so YouTube's brief MSE audio buffer swap never latches userPaused=true or stalls!
  allowUntil=Math.max(allowUntil,Date.now()+3500);
  if(wasPlaying){
   pipTransUntil=Math.max(pipTransUntil,Date.now()+3500);
   userPaused=false;
   window.__aurexExplicitUserPause=false;
  }
  y.setAudioTrack(t);
  // Seamless position + playback continuity guard: if YouTube's MSE swap resets to 0:00 or pauses, snap back immediately!
  var checks=0,restoredSeek=false;
  var iv=setInterval(function(){
   try{
    checks++;
    if(tok!==ytAudSwTok||checks>28){clearInterval(iv);sync_();return;}
    var v2=cur(),y2=ytp();
    if(!v2||!v2.isConnected)return;
    var nowT=v2.currentTime||0;
    try{if(y2&&y2.getCurrentTime&&!isAd(y2)){var yc=y2.getCurrentTime();if(isFinite(yc)&&yc>=0)nowT=yc;}}catch(e){}
    if(savedT>2.0&&nowT<savedT-1.8&&!restoredSeek&&v2.readyState>=1){
     restoredSeek=true;
     try{
      if(y2&&y2.seekTo&&!isAd(y2))y2.seekTo(savedT,true);
      else v2.currentTime=savedT;
     }catch(e){try{v2.currentTime=savedT;}catch(e2){}}
    }
    if(wasPlaying&&v2.paused&&!v2.ended&&!window.__aurexExplicitUserPause){
     allow=true;try{if(y2&&y2.playVideo&&!isAd(y2))y2.playVideo();}catch(e){}allow=false;
     doPlay(v2);
    }
    if(checks>=6&&!v2.seeking&&v2.readyState>=3&&(!wasPlaying||!v2.paused)&&(savedT<=2.0||nowT>=savedT-1.5)){
     clearInterval(iv);
     sync_();
    }
   }catch(e){clearInterval(iv);}
  },90);
 }catch(e){}
}
var activeCapId='',capTrackRefs={},capMetaMap={},ytSyncOn=false,ytSyncLang='',ytSyncAuto=0;
function absCapUrl(u){
 try{
  var s=String(u||'').trim();
  if(!s||/^javascript:/i.test(s)||/^data:/i.test(s))return '';
  return new URL(s,location.href).href;
 }catch(e){return '';}
}
function jwAny(){
 try{
  if(!window.jwplayer)return null;
  var j=window.jwplayer();
  if(j&&typeof j.getCaptionsList==='function')return j;
  j=window.jwplayer(0);
  if(j&&typeof j.getCaptionsList==='function')return j;
 }catch(e){}
 return null;
}
function hlsAny(){
 try{
  var v=cur();
  var cands=[window.hls,window.hlsPlayer,window.HlsPlayer,window.xplayer&&window.xplayer.hls,window.xplayer&&window.xplayer._hls,window.player&&window.player.hls,v&&v.hls,v&&v._hls];
  for(var i=0;i<cands.length;i++){
   var h=cands[i];
   if(h&&Array.isArray(h.subtitleTracks)&&h.subtitleTracks.length>0)return h;
  }
 }catch(e){}
 return null;
}
function vjsPlayers(){
 try{
  if(window.videojs&&typeof window.videojs.getAllPlayers==='function')return window.videojs.getAllPlayers()||[];
 }catch(e){}
 return [];
}
function ytCurVidId(){
 try{
  var m=location.href.match(/(?:[?&]v=|\/shorts\/|\/live\/|\/embed\/)([A-Za-z0-9_-]{11})/);
  return m?m[1]:'';
 }catch(e){return '';}
}
function ytCcBtn(){
 try{
  return document.querySelector('button.ytp-subtitles-button,button.ytm-closed-captioning-button,.ytmClosedCaptioningButtonButton,button[aria-label*="Subtitles" i],button[aria-label*="Captions" i]');
 }catch(e){return null;}
}
function ytActiveState(){
 try{
  var y=ytp();
  if(!y)return {on:0,l:'',a:0};
  var tr=(typeof y.getOption==='function')?(y.getOption('captions','track')||y.getOption('cc','track')):null;
  var lang=(tr&&typeof tr==='object'&&tr.languageCode)?String(tr.languageCode):'';
  var vss=(tr&&typeof tr==='object'&&tr.vssId)?String(tr.vssId):'';
  var isA=(tr&&tr.kind==='asr')||vss.indexOf('a.')===0?1:0;
  var btn=ytCcBtn();
  var pressed=btn?btn.getAttribute('aria-pressed'):null;
  var hasDomCue=!!document.querySelector('.caption-visual-line,.ytp-caption-segment');
  var on=0;
  if(lang){
   on=(pressed==='false'&&!hasDomCue)?0:1;
  }else if(pressed==='true'||hasDomCue){
   on=1;
  }
  if(on&&!lang){
   var tl=(typeof y.getOption==='function'&&y.getOption('captions','tracklist'))||[];
   if(tl&&tl.length){
    lang=String(tl[0].languageCode||'');
    isA=(tl[0].kind==='asr'||String(tl[0].vssId||'').indexOf('a.')===0)?1:0;
   }
  }
  return {on:on,l:lang,a:isA};
 }catch(e){return {on:0,l:'',a:0};}
}
function cleanCueTxt(s){
 try{return String(s||'').replace(/<[^>]+>/g,'').replace(/\{\\[^}]+\}/g,'').replace(/\s+/g,' ').trim();}catch(e){return '';}
}
function readLiveCaptions(v){
 try{
  var out=[],seen={};
  function pushLines(raw){
   var ls=String(raw||'').split('\n');
   for(var k=0;k<ls.length;k++){
    var c=cleanCueTxt(ls[k]);
    if(c&&!seen[c]){seen[c]=1;out.push(c);}
   }
  }
  var y=ytp();
  if(y&&(ytSyncOn||activeCapId.indexOf('yt:')===0||ytActiveState().on===1)){
   var lines=document.querySelectorAll('.caption-visual-line');
   if(lines&&lines.length){
    for(var li=0;li<lines.length;li++){
     var ltx=lines[li]&&lines[li].textContent;
     if(ltx)pushLines(ltx);
    }
   }else{
    var segs=document.querySelectorAll('.ytp-caption-segment,.captions-text span');
    for(var yi=0;yi<segs.length;yi++){
     var tx=segs[yi]&&segs[yi].textContent;
     if(tx)pushLines(tx);
    }
   }
   if(out.length)return out.slice(-2);
  }
  if(!activeCapId||!v)return [];
  var tr=capTrackRefs[activeCapId];
  if(tr&&tr.activeCues&&tr.activeCues.length){
   for(var i=0;i<tr.activeCues.length;i++){
    var ac=tr.activeCues[i];
    if(ac&&ac.text)pushLines(ac.text);
   }
  }
  if(!out.length&&v.textTracks){
   for(var j=0;j<v.textTracks.length;j++){
    var tt=v.textTracks[j];
    if(!tt||tt.mode==='disabled')continue;
    if(tt.kind==='metadata'||tt.kind==='chapters'||tt.kind==='descriptions')continue;
    if(tt.activeCues&&tt.activeCues.length){
     for(var m=0;m<tt.activeCues.length;m++){
      var c2=tt.activeCues[m];
      if(c2&&c2.text)pushLines(c2.text);
     }
    }
   }
  }
  return out.slice(-2);
 }catch(e){return [];}
}
function captions(){
 try{
  if(frameMode&&pipOn)return (Date.now()-kidCapsAt<6000)?kidCaps:'';
  var v=cur(),list=[],seen={},refs={},meta={},hasYtTracks=false;
  var JUNK=/(thumb|thumbs|sprite|sprites|storyboard|storyboards|preview|previews|bif|mosaic|trickplay|scrub|seek_preview|hover|chapters)/i;
  function addCap(id,lbl,lang,url,isAuto,src,refObj,vssId){
   var u=absCapUrl(url);
   if(u&&JUNK.test(u))return;
   var lb=String(lbl||'').trim()||String(lang||'').trim()||'Captions';
   if(JUNK.test(lb))return;
   var baseL=String(lang||'').replace('_','-').split('-')[0].toLowerCase();
   var key=baseL?(baseL+'|'+(isAuto?1:0)):(u||(lb.toLowerCase()+'|'+(isAuto?1:0)));
   if(seen[key])return;
   seen[key]=1;
   if(refObj)refs[id]=refObj;
   meta[id]={l:String(lang||''),a:isAuto?1:0,u:u,v:String(vssId||'')};
   list.push({i:id,n:lb,l:String(lang||''),u:u,a:isAuto?1:0,s:src});
  }
  /* 1. YouTube SPA-safe captionTracks (live getPlayerResponse + captions tracklist module) */
  try{
   var y=ytp();
   var curVid=ytCurVidId();
   var pr=(y&&y.getPlayerResponse&&y.getPlayerResponse())||null;
   if((!pr||!pr.captions)&&window.ytInitialPlayerResponse){
    var initId=window.ytInitialPlayerResponse.videoDetails&&window.ytInitialPlayerResponse.videoDetails.videoId;
    if(!curVid||!initId||initId===curVid)pr=window.ytInitialPlayerResponse;
   }
   var ct=pr&&pr.captions&&pr.captions.playerCaptionsTracklistRenderer&&pr.captions.playerCaptionsTracklistRenderer.captionTracks;
   if(ct&&ct.length){
    for(var i=0;i<ct.length;i++){
     var t=ct[i];if(!t||!t.baseUrl)continue;
     var isA=(t.kind==='asr')||(String(t.vssId||'').indexOf('a.')===0);
     var nm=(t.name&&(t.name.simpleText||(t.name.runs&&t.name.runs[0]&&t.name.runs[0].text)))||t.languageCode||'Captions';
     if(isA&&!/auto/i.test(nm))nm=nm+' (Auto)';
     var bu=String(t.baseUrl);
     if(bu.indexOf('fmt=')<0)bu+=(bu.indexOf('?')>=0?'&':'?')+'fmt=json3';
     hasYtTracks=true;
     addCap('yt:'+i,nm,t.languageCode||'',bu,isA,'yt',null,t.vssId||'');
    }
   }else if(y&&typeof y.getOption==='function'){
    try{if(typeof y.loadModule==='function')y.loadModule('captions');}catch(e2){}
    var tl=y.getOption('captions','tracklist')||[];
    for(var ti0=0;ti0<tl.length;ti0++){
     var tr0=tl[ti0];if(!tr0)continue;
     var isA0=(tr0.kind==='asr')||(String(tr0.vssId||'').indexOf('a.')===0);
     var nm0=tr0.displayName||tr0.languageName||tr0.languageCode||'Captions';
     if(isA0&&!/auto/i.test(nm0))nm0=nm0+' (Auto)';
     hasYtTracks=true;
     addCap('yt:'+ti0,nm0,tr0.languageCode||'','',isA0,'yt',null,tr0.vssId||'');
    }
   }
  }catch(e){}
  /* 2. HTML5 <video> <track> elements & textTracks (all generic, adult, anime, embed sites) */
  if(v&&!hasYtTracks){
   try{
    var trEls=v.querySelectorAll('track');
    for(var ti=0;ti<trEls.length;ti++){
     var te=trEls[ti];
     var kd=(te.kind||'subtitles').toLowerCase();
     if(kd!=='subtitles'&&kd!=='captions'&&kd!=='')continue;
     var tu=te.getAttribute('src')||te.src||'';
     addCap('tr:'+ti,te.label||te.srclang||('Captions '+(ti+1)),te.srclang||'',tu,false,'dom',te.track||null,'');
    }
   }catch(e){}
   try{
    var tts=v.textTracks;
    for(var dj=0;tts&&dj<tts.length;dj++){
     var dt=tts[dj];if(!dt)continue;
     var dk=(dt.kind||'').toLowerCase();
     if(dk!=='subtitles'&&dk!=='captions')continue;
     var dl=dt.label||dt.language||('Captions '+(dj+1));
     addCap('dom:'+dj,dl,dt.language||'','',false,'dom',dt,'');
    }
   }catch(e){}
  }
  /* 3. Video.js remoteTextTracks & textTracks */
  if(!hasYtTracks){
   try{
    var vps=vjsPlayers();
    for(var vi=0;vi<vps.length;vi++){
     var vp=vps[vi];if(!vp)continue;
     var rts=(vp.remoteTextTracks&&vp.remoteTextTracks())||(vp.textTracks&&vp.textTracks());
     if(!rts)continue;
     for(var vj=0;vj<rts.length;vj++){
      var vt=rts[vj];if(!vt)continue;
      var vk=(vt.kind||'subtitles').toLowerCase();
      if(vk!=='subtitles'&&vk!=='captions'&&vk!=='')continue;
      addCap('vjs:'+vi+'_'+vj,vt.label||vt.language||('Captions '+(vj+1)),vt.language||'',vt.src||'',false,'dom',vt,'');
     }
    }
   }catch(e){}
  }
  /* 4. JW Player captions */
  try{
   var jw=jwAny();
   if(jw){
    var jcl=jw.getCaptionsList()||[];
    for(var ji=0;ji<jcl.length;ji++){
     var jc=jcl[ji];if(!jc)continue;
     var jn=String(jc.label||jc.id||'');
     if(!jn||/^off$/i.test(jn))continue;
     addCap('jw:'+ji,jn,jc.language||'',jc.file||'',false,'jw',null,'');
    }
   }
  }catch(e){}
  /* 5. hls.js subtitleTracks */
  try{
   var hl=hlsAny();
   if(hl){
    for(var hi=0;hi<hl.subtitleTracks.length;hi++){
     var ht=hl.subtitleTracks[hi];if(!ht)continue;
     addCap('hls:'+hi,ht.name||ht.lang||('Subtitles '+(hi+1)),ht.lang||'',ht.url||'',false,'hls',null,'');
    }
   }
  }catch(e){}
  /* 6. Adult & streaming player configs (Pornhub, xHamster, XVideos) */
  try{
   for(var gk in window){
    if(gk.indexOf('flashvars_')===0){
     var fv=window[gk];
     var cc=fv&&(fv.closedCaptionsFile||fv.subtitles||fv.captions);
     if(typeof cc==='string')addCap('ph:0','English','en',cc,false,'site',null,'');
     else if(Array.isArray(cc)){
      for(var pi=0;pi<cc.length;pi++){
       var p0=cc[pi];
       if(p0&&(p0.url||p0.file||p0.src))addCap('ph:'+pi,p0.label||p0.lang||'Captions',p0.lang||'',p0.url||p0.file||p0.src,false,'site',null,'');
      }
     }
    }
   }
  }catch(e){}
  try{
   var xh=(window.initials&&window.initials.xplayerSettings&&window.initials.xplayerSettings.subtitles)
    ||(window.initials&&window.initials.videoModel&&window.initials.videoModel.subtitles)
    ||(window.xplayer&&window.xplayer.subtitles);
   if(xh&&typeof xh==='object'){
    if(Array.isArray(xh)){
     for(var xai=0;xai<xh.length;xai++){
      var xa=xh[xai];
      if(xa&&(xa.url||xa.src||xa.file))addCap('xh:'+xai,xa.label||xa.lang||'Captions',xa.lang||'',xa.url||xa.src||xa.file,false,'site',null,'');
     }
    }else{
     var xk=Object.keys(xh);
     for(var xi=0;xi<xk.length;xi++){
      var xv=xh[xk[xi]];
      var xu=(typeof xv==='string')?xv:(xv&&(xv.url||xv.src||xv.file));
      if(xu)addCap('xh:'+xi,(xv&&xv.label)||xk[xi],xk[xi],xu,false,'site',null,'');
     }
    }
   }
  }catch(e){}
  try{
   var xp=window.html5player;
   if(xp&&xp.subtitles&&Array.isArray(xp.subtitles)){
    for(var xvi=0;xvi<xp.subtitles.length;xvi++){
     var xvs=xp.subtitles[xvi];
     if(xvs&&(xvs.url||xvs.src))addCap('xv:'+xvi,xvs.label||xvs.lang||'Captions',xvs.lang||'',xvs.url||xvs.src,false,'site',null,'');
    }
   }
  }catch(e){}
  /* 7. Performance Resource Timing sweep (skip raw YouTube timedtext when YouTube tracks exist!) */
  if(!hasYtTracks){
   try{
    if(window.performance&&performance.getEntriesByType){
     var ents=performance.getEntriesByType('resource')||[];
     var rIdx=0;
     for(var ri=ents.length-1;ri>=0&&rIdx<8;ri--){
      var rn=ents[ri]&&ents[ri].name;
      if(!rn||rn.length>1500||JUNK.test(rn)||rn.indexOf('/api/timedtext')>=0)continue;
      if(/\.(vtt|webvtt|srt|ttml|ass)(\?|#|$)/i.test(rn)){
       addCap('perf:'+(rIdx++),'','',rn,false,'perf',null,'');
      }
     }
    }
   }catch(e){}
  }
  capTrackRefs=refs;
  capMetaMap=meta;
  var ys=ytActiveState();
  return JSON.stringify({l:list,c:activeCapId,ytOn:ys.on,ytLang:ys.l,ytAuto:ys.a});
 }catch(e){return '';}
}
function ensureCueHideStyle(hide){
 try{
  var hid='__aurexCueHide';
  var el=document.getElementById(hid);
  if(hide&&!el){
   el=document.createElement('style');el.id=hid;
   el.textContent='video::cue{opacity:0!important;color:transparent!important;background:transparent!important;}.ytp-caption-window-container,.caption-window{opacity:0!important;pointer-events:none!important;}';
   (document.head||document.documentElement).appendChild(el);
  }else if(!hide&&el){
   el.remove();
  }
 }catch(e){}
}
function applyYtTrackNow(y,lang,isAuto){
 try{
  if(!y||typeof y.setOption!=='function')return;
  var base=String(lang||'').replace('_','-').split('-')[0].toLowerCase();
  var wantAuto=!!isAuto;
  var tl=(typeof y.getOption==='function'&&y.getOption('captions','tracklist'))||[];
  var pick=null;
  for(var i=0;i<tl.length;i++){
   var t=tl[i];if(!t)continue;
   var tb=String(t.languageCode||'').replace('_','-').split('-')[0].toLowerCase();
   var ta=(t.kind==='asr')||(String(t.vssId||'').indexOf('a.')===0);
   if(tb===base&&ta===wantAuto){pick=t;break;}
  }
  if(!pick){
   for(var j=0;j<tl.length;j++){
    var t2=tl[j];if(!t2)continue;
    var tb2=String(t2.languageCode||'').replace('_','-').split('-')[0].toLowerCase();
    if(tb2===base){pick=t2;break;}
   }
  }
  if(!pick){
   pick={languageCode:lang,vssId:(wantAuto?'a.':'')+lang};
   if(wantAuto)pick.kind='asr';
  }
  y.setOption('captions','track',pick);
 }catch(e){}
}
function syncYtCaption(lang,isAuto){
 try{
  if(fwd('syncYtCaption',[lang,isAuto]))return;
  var l=String(lang||'').trim();
  var a=!!isAuto;
  var y=ytp();
  if(!l){
   ytSyncOn=false;ytSyncLang='';ytSyncAuto=0;
   activeCapId='';
   ensureCueHideStyle(false);
   if(y){
    try{if(typeof y.setOption==='function')y.setOption('captions','track',{});}catch(e){}
   }
   var bOff=ytCcBtn();
   if(bOff&&bOff.getAttribute('aria-pressed')==='true'){try{bOff.click();}catch(e){}}
   return;
  }
  var curSt=ytActiveState();
  var curBase=String(curSt.l||'').replace('_','-').split('-')[0].toLowerCase();
  var wantBase=l.replace('_','-').split('-')[0].toLowerCase();
  var alreadySame=(curSt.on===1&&curBase===wantBase&&(!!curSt.a)===a);
  ytSyncOn=true;ytSyncLang=l;ytSyncAuto=a?1:0;
  activeCapId='yt:'+l+':'+(a?1:0);
  ensureCueHideStyle(true);
  if(alreadySame||!y)return;
  try{if(typeof y.loadModule==='function')y.loadModule('captions');}catch(e){}
  try{if(typeof y.toggleSubtitlesOn==='function')y.toggleSubtitlesOn();}catch(e){}
  var bOn=ytCcBtn();
  if(bOn&&bOn.getAttribute('aria-pressed')==='false'){try{bOn.click();}catch(e){}}
  applyYtTrackNow(y,l,a);
  setTimeout(function(){if(ytSyncOn&&ytSyncLang===l)applyYtTrackNow(ytp(),l,a);},300);
 }catch(e){}
}
function setCaption(id){
 try{
  if(fwd('setCaption',[id]))return;
  activeCapId=String(id||'');
  var v=cur();
  if(v&&v.textTracks){
   for(var i=0;i<v.textTracks.length;i++){
    try{v.textTracks[i].mode='disabled';}catch(e){}
   }
  }
  try{var jw=jwAny();if(jw&&jw.setCurrentCaptions)jw.setCurrentCaptions(0);}catch(e){}
  try{var hl=hlsAny();if(hl&&typeof hl.subtitleTrack==='number')hl.subtitleTrack=-1;}catch(e){}
  if(!activeCapId){
   syncYtCaption('',false);
   return;
  }
  ensureCueHideStyle(true);
  if(activeCapId.indexOf('yt:')===0){
   var ym=capMetaMap[activeCapId];
   if(ym&&ym.l)syncYtCaption(ym.l,!!ym.a);
  }else if(activeCapId.indexOf('dom:')===0||activeCapId.indexOf('tr:')===0||activeCapId.indexOf('vjs:')===0){
   var tr=capTrackRefs[activeCapId];
   if(!tr&&v&&v.textTracks&&activeCapId.indexOf('dom:')===0){
    tr=v.textTracks[parseInt(activeCapId.slice(4),10)];
   }
   if(tr){tr.mode='hidden';capTrackRefs[activeCapId]=tr;}
  }else if(activeCapId.indexOf('jw:')===0){
   var ji=parseInt(activeCapId.slice(3),10);
   var jw2=jwAny();if(jw2&&jw2.setCurrentCaptions)jw2.setCurrentCaptions(ji);
  }else if(activeCapId.indexOf('hls:')===0){
   var hi=parseInt(activeCapId.slice(4),10);
   var hl2=hlsAny();if(hl2&&typeof hl2.subtitleTrack==='number')hl2.subtitleTrack=hi;
   if(v&&v.textTracks){
    for(var k=0;k<v.textTracks.length;k++){
     var tk2=v.textTracks[k];
     if(tk2&&(tk2.kind==='subtitles'||tk2.kind==='captions'))tk2.mode='hidden';
    }
   }
  }
 }catch(e){}
}
function fetchCaption(reqId,url){
 try{
  if(fwd('fetchCaption',[reqId,url]))return;
  var id=String(reqId||''),u=String(url||'');
  function reply(txt){
   if(isTop){try{window.AurexMedia&&window.AurexMedia.subData&&window.AurexMedia.subData(id,String(txt||''));}catch(e){}}
   else{try{window.parent.postMessage({lq:1,t:'subdata',id:id,v:String(txt||'')},'*');}catch(e){}}
  }
  if(!u){reply('');return;}
  if(u.indexOf('/api/timedtext')>=0){
   var lm=u.match(/[?&]tlang=([^&]+)/)||u.match(/[?&]lang=([^&]+)/);
   var lang=lm?decodeURIComponent(lm[1]).toLowerCase():'';
   var isA=/[?&]kind=asr\b/i.test(u)?1:0;
   var ck=(lang.replace('_','-').split('-')[0]||'und')+'|'+isA;
   if(window.__axYtSubCache&&window.__axYtSubCache[ck]){reply(window.__axYtSubCache[ck]);return;}
   if(window.__axYtPot&&u.indexOf('pot=')<0){u+=(u.indexOf('?')>=0?'&':'?')+'pot='+window.__axYtPot;}
  }
  fetch(u,{credentials:'include'}).then(function(r){return r.ok?r.text():'';}).then(function(t){reply(t||'');}).catch(function(){
   fetch(u,{credentials:'omit'}).then(function(r2){return r2.ok?r2.text():'';}).then(function(t2){reply(t2||'');}).catch(function(){reply('');});
  });
 }catch(e){}
}
window.__lqPip={armTransition:armTransition,qualities:qualities,setQuality:setQuality,audioTracks:audioTracks,setAudioTrack:setAudioTrack,captions:captions,setCaption:setCaption,syncYtCaption:syncYtCaption,fetchCaption:fetchCaption,setSource:setSource,setPlay:setPlay,mute:mute,fit:fit,info:info,seekAbs:seekAbs,rate:rate,syncOut:syncOut,syncIn:syncIn,enter:enter,exit:exit,toggle:toggle,pause:pause,resume:resume,seek:seek,report:report,revive:revive,enterAudio:enterAudio,exitAudio:exitAudio,setAudioPlay:setAudioPlay,toggleAudio:toggleAudio,nextTrack:nextTrack,prevTrack:prevTrack,hasNextTrack:hasNextTrack,hasAudio:hasAudio,reportAudio:reportAudio};
report();
reportAudio();
})()"""
val PIP_JS: String by lazy { buildString(85600) { append(PIP_JS_P1); append(PIP_JS_P2); append(PIP_JS_P3); append(PIP_JS_P4) } }

}
