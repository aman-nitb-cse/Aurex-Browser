package com.aurex.browser

/**
 * Smart Universal Dark & Light Website Engine (DarkEngine v3):
 *
 *  - Works cleanly on EVERY website with zero Chromium double-inversion (BrowserState disables
 *    WebView's blind algorithmic darkener so DarkEngine has 100% deterministic control).
 *  - Dark websites ON:
 *      1. Native dark first: reports `prefers-color-scheme: dark`, sends `Sec-CH-Prefers-Color-Scheme: dark`,
 *         and promotes `@media (prefers-color-scheme: dark)` CSS rules even when Android is in Light mode.
 *      2. Automatic pixel-accurate detection: samples a 16-point viewport grid, primary content containers,
 *         CSS background gradients, and visible text luminance.
 *           - If the website is genuinely dark already -> leaves its real native dark theme untouched AND
 *             smoothly darkens any stubborn bright-white cards/modals/tables inside it.
 *           - If the website is white/light (or dark-header + white-body) -> installs sleek OLED Smart Dark
 *             (`invert(0.925) hue-rotate(180deg) contrast(103%)`) while counter-inverting only true media
 *             (photos, videos, canvas, cross-origin players) so zero cards/headers stay white.
 *  - Dark websites OFF:
 *      * Removes dark filter & stubborn-block patches immediately, forces `prefers-color-scheme: light`
 *        and `color-scheme: light only`, and neutralizes `@media (prefers-color-scheme: dark)` rules.
 */
internal object DarkEngine {
    /**
     * Hosts with native dark themes or dark-first video UIs:
     * Given a brief grace window to render natively before smart verification checks if the page stayed light.
     */
    private val NATIVE_HOSTS = Regex(
        """(^|\.)(youtube|youtu|youtube-nocookie|google|github|gitlab|reddit|x|twitter|duckduckgo|bing|chatgpt|openai|claude|stackoverflow|discord|spotify|vimeo|dailymotion|twitch|netflix|primevideo|hotstar|jiocinema|pornhub|xvideos\d*|xnxx\d*|xhamster\d*|spankbang|eporner|redtube|youporn|tube8|perverzija)\."""
    )

    /** Sites that also read `Sec-CH-Prefers-Color-Scheme` on the server or bind theme deeply at load time. */
    private val SERVER_THEME_HOSTS = Regex(
        """(^|\.)(youtube|youtu|youtube-nocookie|google|bing|duckduckgo|search\.brave|github|gitlab|reddit|wikipedia|wikimedia|vimeo|dailymotion|twitch|netflix|primevideo|hotstar|jiocinema|x|twitter|chatgpt|openai|claude|stackoverflow)\."""
    )

    /** Hosts that prefer native darkening / prefers-color-scheme before falling back to smart OLED dark. */
    fun isNativeHost(host: String?): Boolean = !host.isNullOrBlank() && NATIVE_HOSTS.containsMatchIn(host.lowercase())

    /** Hosts that benefit from a clean no-cache reload with `Sec-CH-Prefers-Color-Scheme` on dark<->light flip. */
    fun needsReloadOnFlip(host: String?): Boolean = !host.isNullOrBlank() && SERVER_THEME_HOSTS.containsMatchIn(host.lowercase())

    fun hostKey(host: String?): String = host.orEmpty().lowercase().removePrefix("www.")

    /** Fast ~70-byte config push when DOCUMENT_START_SCRIPT already installed `window.__aurexDark` (returns "1" if applied, "0" if missing). */
    fun fastApplyJs(cfgJson: String): String =
        "(function(){if(window.__aurexDark){window.__aurexDark.apply($cfgJson);return 1;}return 0;})()"

    /** Full fallback injection used ONLY if `fastApplyJs` reported `window.__aurexDark` missing (legacy WebViews). */
    fun applyJs(cfgJson: String): String =
        "(function(){if(!window.__aurexDark){$JS}if(window.__aurexDark){window.__aurexDark.apply($cfgJson);}})();"

    /** Idempotent: safe to run as document-start script AND again from onPageCommitVisible / onPageFinished. */
    val JS = """(function(){
if(window.__aurexDark)return;
if(!/^https?:${'$'}/.test(location.protocol))return;
var IS_TOP=(window===window.top);
var H=location.hostname||'',ID='aurex-dark',LID='aurex-light',PID='aurex-dark-patch';
var cfg={on:false,light:false,nativeDark:false};
var pushedCfg=null;
var tm=0,mo=null,rootMo=null,lmo=null,pend=new Map(),timers=[];
var INV='invert(0.925) hue-rotate(180deg)';
var COUNTER='invert(1) hue-rotate(180deg)';
var PCS_DARK=/prefers-color-scheme\s*:\s*dark/i;
var PCS_LIGHT=/prefers-color-scheme\s*:\s*light/i;
var savedMedia=typeof WeakMap==='function'?new WeakMap():null;
var patchedRules=[],disabledLinks=[],promotedRules=[],promotedLinks=[],mqls=[];
var origMetaCs=null;

function readCfg(){
 if(pushedCfg){cfg=pushedCfg;return cfg;}
 try{
  var API=window.AurexDark;
  if(API&&typeof API.cfg==='function'){cfg=JSON.parse(API.cfg(H));return cfg;}
 }catch(e){}
 cfg={on:false,light:false,nativeDark:false};
 return cfg;
}

/* ---- Live window.matchMedia override for prefers-color-scheme ---- */
var origMM=window.matchMedia&&window.matchMedia.bind(window);
function wantedScheme(){
 if(cfg.light)return 'light';
 if(cfg.on||cfg.nativeDark)return 'dark';
 return '';
}
function evalScheme(q){
 var ws=wantedScheme();
 if(!ws)return null;
 if(PCS_DARK.test(q))return ws==='dark';
 if(PCS_LIGHT.test(q))return ws==='light';
 return null;
}
if(origMM&&!window.__aurexMmHook){
 window.__aurexMmHook=1;
 window.matchMedia=function(query){
  var q=String(query||'');
  var real=origMM(q);
  if(!PCS_DARK.test(q)&&!PCS_LIGHT.test(q))return real;
  var ls=[],onch=null;
  var cur=evalScheme(q);
  var lastM=(cur!==null)?cur:!!real.matches;
  var proxy={
   get media(){return q;},
   get matches(){var v=evalScheme(q);return v!==null?v:!!real.matches;},
   get onchange(){return onch;},
   set onchange(fn){onch=(typeof fn==='function')?fn:null;},
   addListener:function(fn){if(typeof fn==='function'&&ls.indexOf(fn)<0)ls.push(fn);},
   removeListener:function(fn){var i=ls.indexOf(fn);if(i>=0)ls.splice(i,1);},
   addEventListener:function(t,fn){if(t==='change'&&typeof fn==='function'&&ls.indexOf(fn)<0)ls.push(fn);},
   removeEventListener:function(t,fn){if(t==='change'){var i=ls.indexOf(fn);if(i>=0)ls.splice(i,1);}},
   dispatchEvent:function(ev){
    if(onch)try{onch.call(proxy,ev);}catch(e){}
    for(var i=0;i<ls.length;i++)try{ls[i].call(proxy,ev);}catch(e){}
    return true;
   },
   __sync:function(){
    var now=proxy.matches;
    if(now===lastM)return;
    lastM=now;
    var ev={type:'change',media:q,matches:now,target:proxy,currentTarget:proxy};
    proxy.dispatchEvent(ev);
   }
  };
  if(mqls.length<120)mqls.push(proxy);
  return proxy;
 };
}
function notifyMqls(){
 for(var i=0;i<mqls.length;i++)try{mqls[i].__sync();}catch(e){}
}

/* ---- Promote native @media (prefers-color-scheme: dark) when device is in Light mode ---- */
function promoteRuleList(rules){
 if(!rules)return;
 for(var i=0;i<rules.length;i++){
  var r=rules[i];if(!r)continue;
  try{
   if(r.media&&r.media.mediaText&&PCS_DARK.test(r.media.mediaText)){
    if(savedMedia&&!savedMedia.has(r)){
     savedMedia.set(r,r.media.mediaText);
     promotedRules.push(r);
    }
    r.media.mediaText=r.media.mediaText.replace(/\(?\s*prefers-color-scheme\s*:\s*dark\s*\)?/gi,'all');
   }
   if(r.cssRules&&r.cssRules.length)promoteRuleList(r.cssRules);
  }catch(e){}
 }
}
function promoteDarkCss(){
 if(!cfg.on)return;
 // Only needed when Chromium's own CSS media query isn't already matching dark!
 var sysDark=false;
 try{sysDark=!!(origMM&&origMM('(prefers-color-scheme: dark)').matches);}catch(e){}
 if(!sysDark){
  try{
   var links=document.querySelectorAll('link[rel~="stylesheet" i][media]');
   for(var i=0;i<links.length;i++){
    var lk=links[i],mt=lk.getAttribute('media')||'';
    if(PCS_DARK.test(mt)&&!lk.hasAttribute('data-ad-origm')){
     lk.setAttribute('data-ad-origm',mt);
     lk.setAttribute('media',mt.replace(/\(?\s*prefers-color-scheme\s*:\s*dark\s*\)?/gi,'all'));
     promotedLinks.push(lk);
    }
   }
  }catch(e){}
  try{
   var ss=document.styleSheets;
   for(var j=0;j<ss.length;j++){
    try{
     var s=ss[j];
     if(s.ownerNode&&(s.ownerNode.id===ID||s.ownerNode.id===LID||s.ownerNode.id===PID))continue;
     if(s.media&&s.media.mediaText&&PCS_DARK.test(s.media.mediaText)){
      if(savedMedia&&!savedMedia.has(s)){savedMedia.set(s,s.media.mediaText);promotedRules.push(s);}
      s.media.mediaText='all';
      continue;
     }
     if(s.cssRules)promoteRuleList(s.cssRules);
    }catch(e){}
   }
  }catch(e){}
 }
 try{
  var html=document.documentElement;
  if(html&&H.indexOf('wikipedia')>=0&&html.classList){
   html.classList.remove('skin-theme-clientpref-day');
   html.classList.add('skin-theme-clientpref-night');
  }
 }catch(e){}
}
function restorePromotedDarkCss(){
 if(savedMedia){
  for(var k=0;k<promotedRules.length;k++){
   try{var r=promotedRules[k],orig=savedMedia.get(r);if(orig&&r.media)r.media.mediaText=orig;}catch(e){}
  }
  promotedRules=[];
 }
 for(var i=0;i<promotedLinks.length;i++){
  try{
   var lk=promotedLinks[i],om=lk.getAttribute('data-ad-origm');
   if(om!==null){lk.setAttribute('media',om);lk.removeAttribute('data-ad-origm');}
  }catch(e){}
 }
 promotedLinks=[];
}

/* ---- Force Light Mode (neutralizes system-dark prefers-color-scheme: dark!) ---- */
function patchRuleList(rules){
 if(!rules)return;
 for(var i=0;i<rules.length;i++){
  var r=rules[i];if(!r)continue;
  try{
   if(r.media&&r.media.mediaText&&PCS_DARK.test(r.media.mediaText)){
    if(savedMedia&&!savedMedia.has(r)){savedMedia.set(r,r.media.mediaText);patchedRules.push(r);}
    r.media.mediaText=r.media.mediaText.replace(/\(?\s*prefers-color-scheme\s*:\s*dark\s*\)?/gi,'not all');
   }
   if(r.cssRules&&r.cssRules.length)patchRuleList(r.cssRules);
  }catch(e){}
 }
}
function stripDarkCss(){
 if(!cfg.light)return;
 try{
  var links=document.querySelectorAll('link[rel~="stylesheet" i][media]');
  for(var i=0;i<links.length;i++){
   var lk=links[i];
   if(PCS_DARK.test(lk.getAttribute('media')||'')&&!lk.disabled){
    lk.disabled=true;lk.setAttribute('data-al-dis','1');disabledLinks.push(lk);
   }
  }
 }catch(e){}
 try{
  var ss=document.styleSheets;
  for(var j=0;j<ss.length;j++){
   try{
    var s=ss[j];
    if(s.ownerNode&&s.ownerNode.id===LID)continue;
    if(s.media&&s.media.mediaText&&PCS_DARK.test(s.media.mediaText)){
     if(savedMedia&&!savedMedia.has(s)){savedMedia.set(s,s.media.mediaText);patchedRules.push(s);}
     s.media.mediaText='not all';
     continue;
    }
    if(s.cssRules)patchRuleList(s.cssRules);
   }catch(e){}
  }
 }catch(e){}
 try{
  var html=document.documentElement;
  if(html){
   if(H.indexOf('youtube')>=0&&html.hasAttribute('dark'))html.removeAttribute('dark');
   if(H.indexOf('wikipedia')>=0&&html.classList){
    html.classList.remove('skin-theme-clientpref-night','skin-theme-clientpref-os');
    html.classList.add('skin-theme-clientpref-day');
   }
  }
 }catch(e){}
}
function applyLight(){
 restorePromotedDarkCss();
 var h=document.head||document.documentElement;
 if(h&&!document.getElementById(LID)){
  var st=document.createElement('style');
  st.id=LID;
  st.textContent=':root,html,body{color-scheme:light only!important;}';
  h.appendChild(st);
 }
 try{
  var ms=document.querySelectorAll('meta[name="color-scheme" i]');
  if(ms.length>0){
   if(origMetaCs===null)origMetaCs=ms[0].getAttribute('content')||'';
   for(var i=0;i<ms.length;i++)ms[i].setAttribute('content','light');
  }else if(h){
   var m=document.createElement('meta');
   m.name='color-scheme';m.content='light';m.setAttribute('data-al-meta','1');
   h.appendChild(m);
  }
 }catch(e){}
 stripDarkCss();
 if(!lmo&&document.documentElement){
  try{
   var lmoT=0;
   lmo=new MutationObserver(function(ms){
    if(!cfg.light||lmoT)return;
    var need=false;
    for(var i=0;i<ms.length&&!need;i++){
     var a=ms[i].addedNodes;
     for(var j=0;a&&j<a.length;j++){
      var n=a[j];
      if(n&&n.nodeType===1&&(n.tagName==='STYLE'||n.tagName==='LINK'||n.tagName==='META')){need=true;break;}
     }
     if(!need&&ms[i].type==='attributes'&&ms[i].attributeName==='dark')need=true;
    }
    if(need){lmoT=setTimeout(function(){lmoT=0;if(cfg.light)stripDarkCss();},280);}
   });
   lmo.observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['dark']});
  }catch(e){}
 }
}
function clearLight(){
 if(lmo){try{lmo.disconnect();}catch(e){}lmo=null;}
 var st=document.getElementById(LID);if(st)st.remove();
 try{
  var gen=document.querySelectorAll('meta[data-al-meta="1"]');
  for(var i=0;i<gen.length;i++)gen[i].remove();
  if(origMetaCs!==null){
   var ms=document.querySelectorAll('meta[name="color-scheme" i]');
   for(var j=0;j<ms.length;j++)ms[j].setAttribute('content',origMetaCs);
   origMetaCs=null;
  }
 }catch(e){}
 if(savedMedia){
  for(var k=0;k<patchedRules.length;k++){
   try{var r=patchedRules[k],orig=savedMedia.get(r);if(orig&&r.media)r.media.mediaText=orig;}catch(e){}
  }
  patchedRules=[];
 }
 for(var d=0;d<disabledLinks.length;d++){
  try{disabledLinks[d].disabled=false;disabledLinks[d].removeAttribute('data-al-dis');}catch(e){}
 }
 disabledLinks=[];
}

/* ---- Stubborn bright-white block fixer for native-dark websites ---- */
function installPatchCss(){
 var h=document.head||document.documentElement;
 if(!h||document.getElementById(PID))return;
 var st=document.createElement('style');
 st.id=PID;
 st.textContent='[data-ad-wfix]{background-color:#161922!important;background-image:none!important;color:#e6e9f2!important;border-color:rgba(255,255,255,0.12)!important;}'
  +'[data-ad-wfix] h1,[data-ad-wfix] h2,[data-ad-wfix] h3,[data-ad-wfix] h4,[data-ad-wfix] p,[data-ad-wfix] li,[data-ad-wfix] span,[data-ad-wfix] td,[data-ad-wfix] th,[data-ad-wfix] label{color:#e6e9f2!important;}'
  +'[data-ad-wfix] a{color:#6eb2ff!important;}'
  +'[data-ad-wfix] input,[data-ad-wfix] textarea,[data-ad-wfix] select{background-color:#1f2433!important;color:#f0f3fc!important;border-color:rgba(255,255,255,0.18)!important;}';
 h.appendChild(st);
}
function clearWhiteBlockPatches(){
 var st=document.getElementById(PID);if(st)st.remove();
 try{
  var els=document.querySelectorAll('[data-ad-wfix]');
  for(var i=0;i<els.length;i++)els[i].removeAttribute('data-ad-wfix');
 }catch(e){}
}
function patchStubbornWhiteBlocks(){
 if(!IS_TOP||!cfg.on||document.getElementById(ID)||!document.body)return;
 try{
  var cand=document.querySelectorAll('main,article,section,aside,form,table,pre,code,[role="dialog"],[role="main"],.card,.modal,.panel');
  var fixed=0,lim=Math.min(cand.length,80);
  for(var i=0;i<lim;i++){
   var el=cand[i];
   if(!el||el.hasAttribute('data-ad-wfix')||el.offsetParent===null)continue;
   var cs=getComputedStyle(el);
   var bgL=parseLum(cs.backgroundColor);
   if(bgL===null||bgL<0.80)continue;
   var fgL=parseLum(cs.color);
   if(fgL!==null&&fgL>0.46)continue;
   var r=el.getBoundingClientRect();
   if(r.width<90||r.height<44)continue;
   if((el.textContent||'').trim().length<12)continue;
   el.setAttribute('data-ad-wfix','');
   fixed++;
  }
  if(fixed>0)installPatchCss();
 }catch(e){}
}

/* ---- Smart OLED Whole-Page Dark Engine (zero double-inversion, zero white cards!) ---- */
function css(){
 return 'html{background-color:#ffffff!important;min-height:100vh!important;filter:'+INV+' contrast(103%)!important;color-scheme:light!important;}'
 +'body{min-height:100vh!important;}'
 +'input,textarea,select,button{color-scheme:light!important;}'
 +'img:not([data-ad-k]),picture,video,canvas,embed,object,[data-ad-bg],[data-ad-xframe]{filter:'+COUNTER+'!important;}'
 +'picture img,picture source,[data-ad-bg] img,[data-ad-bg] picture,[data-ad-bg] video,[data-ad-bg] canvas,[data-ad-bg] [data-ad-bg]{filter:none!important;}'
 +'svg image{filter:'+COUNTER+'!important;}'
 +':fullscreen,:-webkit-full-screen{filter:'+COUNTER+'!important;background:#000!important;}'
 +':fullscreen video,:fullscreen img,:fullscreen canvas,:fullscreen iframe,:-webkit-full-screen video,:-webkit-full-screen img{filter:none!important;}';
}
function install(){
 if(!IS_TOP||window.__lqPipOn)return;
 clearWhiteBlockPatches();
 if(document.getElementById(ID))return;
 var st=document.createElement('style');st.id=ID;st.textContent=css();
 (document.head||document.documentElement).appendChild(st);
}
function uninstall(){var s=document.getElementById(ID);if(s)s.remove();}

function parseLum(c){
 var m=c&&c.match(/[\d.]+/g);if(!m||m.length<3)return null;
 var a=m.length>3?parseFloat(m[3]):1;if(a<0.38)return null;
 return (0.2126*m[0]+0.7152*m[1]+0.0722*m[2])/255;
}
function parseGradLum(bgImg){
 if(!bgImg||bgImg==='none'||bgImg.indexOf('gradient(')<0)return null;
 var ms=bgImg.match(/rgba?\([^)]+\)/g);
 if(!ms||!ms.length)return null;
 var sum=0,cnt=0;
 for(var i=0;i<ms.length&&i<6;i++){
  var l=parseLum(ms[i]);
  if(l!==null){sum+=l;cnt++;}
 }
 return cnt>0?(sum/cnt):null;
}
function effBg(el){
 while(el&&el.nodeType===1){
  var cs=getComputedStyle(el);
  var l=parseLum(cs.backgroundColor);
  if(l!==null)return l;
  var gl=parseGradLum(cs.backgroundImage);
  if(gl!==null)return gl;
  el=el.parentElement;
 }
 return 1;
}
function sampleTextDarkRatio(){
 try{
  var nodes=document.querySelectorAll('h1,h2,h3,p,li,a,label,td,span');
  var total=0,darkTxt=0;
  var vh=Math.max(innerHeight||640,1);
  for(var i=0;i<nodes.length&&total<22;i++){
   var el=nodes[i];
   if(!el||el.children.length>3)continue;
   var t=(el.textContent||'').trim();
   if(t.length<3)continue;
   var r=el.getBoundingClientRect();
   if(r.width<16||r.height<8||r.bottom<0||r.top>vh)continue;
   var fl=parseLum(getComputedStyle(el).color);
   if(fl===null)continue;
   total++;
   if(fl<0.44)darkTxt++;
  }
  return total>=3?(darkTxt/total):null;
 }catch(e){return null;}
}
function pageIsTrulyDark(){
 try{
  var body=document.body,de=document.documentElement;
  if(!body||!de)return false;
  var hadFilter=!!document.getElementById(ID);
  if(hadFilter)uninstall();
  var bodyBg=parseLum(getComputedStyle(body).backgroundColor);
  var htmlBg=parseLum(getComputedStyle(de).backgroundColor);
  var rootBg=(bodyBg!==null)?bodyBg:((htmlBg!==null)?htmlBg:1);
  var mainEl=document.querySelector('main,article,[role="main"],#__next,#root,#app,#content,.content');
  var mainBg=mainEl?effBg(mainEl):rootBg;
  var vw=Math.max(innerWidth||360,1),vh=Math.max(innerHeight||640,1);
  var pts=[
   [.15,.18],[.38,.18],[.62,.18],[.85,.18],
   [.15,.40],[.38,.40],[.62,.40],[.85,.40],
   [.15,.62],[.38,.62],[.62,.62],[.85,.62],
   [.15,.84],[.38,.84],[.62,.84],[.85,.84]
  ];
  var n=0,d=0,bright=0;
  for(var i=0;i<pts.length;i++){
   var el=document.elementFromPoint(vw*pts[i][0],vh*pts[i][1]);
   if(el){
    n++;
    var lum=effBg(el);
    if(lum<0.38)d++;
    else if(lum>0.58)bright++;
   }
  }
  var darkTextRatio=sampleTextDarkRatio();
  var isDark=false;
  // A page is ONLY considered already dark if surfaces are truly dark AND text isn't dark-on-light!
  if(darkTextRatio!==null&&darkTextRatio>=0.55){
   isDark=false;
  }else if(mainBg>0.55&&bright>=Math.ceil(n*0.28)){
   isDark=false;
  }else if(n>0&&d>=Math.ceil(n*0.62)&&bright<=Math.floor(n*0.25)){
   isDark=true;
  }else if(rootBg<0.34&&mainBg<0.40&&bright<=Math.floor(n*0.25)&&(darkTextRatio===null||darkTextRatio<0.40)){
   isDark=true;
  }
  if(hadFilter&&!isDark)install();
  return isDark;
 }catch(e){return false;}
}
function detect(){
 if(!IS_TOP||!cfg.on||!document.body)return;
 if(window.__lqPipOn){uninstall();return;}
 promoteDarkCss();
 if(pageIsTrulyDark()){
  uninstall();
  patchStubbornWhiteBlocks();
 }else{
  install();
 }
}
var SVG_RE=/\.svg(\?|#|${'$'})|^data:image\/svg|image\/svg/i;
function markImg(img){
 try{
  var s=img.currentSrc||img.src||'';
  if(SVG_RE.test(s)){
   var r=img.getBoundingClientRect();
   if(r.width>0&&r.width<=48&&r.height>0&&r.height<=48)img.setAttribute('data-ad-k','');
   else if(img.hasAttribute('data-ad-k'))img.removeAttribute('data-ad-k');
  }else if(img.hasAttribute('data-ad-k')){
   img.removeAttribute('data-ad-k');
  }
 }catch(e){}
}
function markIframe(fr){
 try{
  var src=fr.getAttribute('src')||'';
  var cross=false;
  if(/^https?:/i.test(src)){
   try{cross=(new URL(src,location.href).origin!==location.origin);}catch(e){cross=true;}
  }
  if(cross){
   var low=src.toLowerCase();
   var mediaEmbed=/(youtube|youtu\.be|vimeo|dailymotion|twitch|player|embed|video|stream|maps\.google|recaptcha|hcaptcha|turnstile)/.test(low);
   if(mediaEmbed)fr.setAttribute('data-ad-xframe','');
   else if(fr.hasAttribute('data-ad-xframe'))fr.removeAttribute('data-ad-xframe');
  }else if(fr.hasAttribute('data-ad-xframe')){
   fr.removeAttribute('data-ad-xframe');
  }
 }catch(e){}
}
function markBg(el){
 var tn=el.tagName;
 if(!tn||tn==='HTML'||tn==='BODY'||tn==='IMG'||tn==='PICTURE'||tn==='VIDEO'||tn==='CANVAS'||tn==='IFRAME'||tn==='SCRIPT'||tn==='STYLE'||tn==='svg'||tn==='SVG')return;
 if(el.hasAttribute('data-ad-bg'))return;
 if(el.children&&el.children.length>2)return;
 if(el.querySelector&&el.querySelector('p,h1,h2,h3,h4,h5,h6,article,section,main,header,footer,nav,ul,ol,li,table,form,input,textarea,select,button'))return;
 var txt=(el.textContent||'').trim();
 if(txt.length>16)return;
 var cs=getComputedStyle(el);
 var b=cs.backgroundImage;
 if(!b||b==='none'||b.indexOf('url(')<0)return;
 if(SVG_RE.test(b))return;
 var bgRep=cs.backgroundRepeat||'';
 if(bgRep==='repeat'||bgRep==='repeat-x'||bgRep==='repeat-y')return;
 var r=el.getBoundingClientRect();
 if(r.width<24||r.height<24)return;
 if(r.width>=innerWidth*0.88&&r.height>=innerHeight*0.52)return;
 el.setAttribute('data-ad-bg','');
}
function mark(el){
 if(el.nodeType!==1)return;
 if(el.tagName==='IMG')markImg(el);
 else if(el.tagName==='IFRAME')markIframe(el);
 else markBg(el);
}
function queue(n,deep){if(!IS_TOP||!n||n.nodeType!==1)return;pend.set(n,deep||pend.get(n)||false);if(!tm)tm=setTimeout(flush,80);}
function flush(){
 tm=0;var c=0,it=pend.entries(),x;
 if(document.hidden||!document.getElementById(ID)){pend.clear();return;}
 while(c<160&&!(x=it.next()).done){
  var n=x.value[0],deep=x.value[1];pend.delete(n);c++;
  if(!n.isConnected)continue;
  try{mark(n);if(deep&&n.querySelectorAll){var d=n.querySelectorAll('img,iframe,div,span,a,figure'),lim=Math.min(d.length,220),i;for(i=0;i<lim;i++)mark(d[i]);for(i=lim;i<d.length;i++)pend.set(d[i],false);}}catch(e){}
 }
 if(pend.size)tm=setTimeout(flush,80);
}
function observe(){
 if(!IS_TOP||!document.documentElement)return;
 if(!rootMo){
  try{
   var redetectT=0;
   rootMo=new MutationObserver(function(){
    if(!cfg.on||redetectT)return;
    redetectT=setTimeout(function(){redetectT=0;if(cfg.on){detect();if(document.getElementById(ID))queue(document.documentElement,true);}},240);
   });
   rootMo.observe(document.documentElement,{attributes:true,attributeFilter:['class','data-theme','data-color-mode','data-bs-theme','style']});
   if(document.body)rootMo.observe(document.body,{attributes:true,attributeFilter:['class','data-theme','style']});
  }catch(e){}
 }
 if(!mo){
  try{
   // Subtree childList ONLY (zero attribute thrashing during scroll/hover animations on low-end phones!)
   mo=new MutationObserver(function(ms){
    if(!document.getElementById(ID))return;
    for(var i=0;i<ms.length;i++){
     var a=ms[i].addedNodes;
     for(var j=0;a&&j<a.length;j++)queue(a[j],true);
    }
   });
   mo.observe(document.documentElement,{childList:true,subtree:true});
  }catch(e){}
 }
}
document.addEventListener('load',function(e){var t=e.target;if(t&&t.tagName==='IMG'&&cfg.on&&IS_TOP&&document.getElementById(ID))markImg(t);},true);
function clearTimers(){for(var i=0;i<timers.length;i++)clearTimeout(timers[i]);timers=[];}
function stopDark(){clearTimers();uninstall();clearWhiteBlockPatches();restorePromotedDarkCss();if(mo){try{mo.disconnect();}catch(e){}mo=null;}if(rootMo){try{rootMo.disconnect();}catch(e){}rootMo=null;}pend.clear();}
function scheduleChecks(delays){
 clearTimers();
 delays.forEach(function(t){
  timers.push(setTimeout(function(){
   detect();
   if(document.getElementById(ID))queue(document.documentElement,true);
  },t));
 });
}
function begin(){
 readCfg();
 notifyMqls();
 if(cfg.light){
  stopDark();
  applyLight();
  clearTimers();
  [200,800,2000].forEach(function(t){timers.push(setTimeout(stripDarkCss,t));});
  return;
 }
 clearLight();
 if(!cfg.on||!IS_TOP){stopDark();return;}
 promoteDarkCss();
 observe();
 if(cfg.nativeDark){
  // Native-dark host: brief grace window for its real dark theme, then verify & auto-fallback if bright!
  uninstall();
  scheduleChecks([450,1300,2800]);
  return;
 }
 if(document.body){detect();queue(document.documentElement,true);}
 scheduleChecks([120,480,1250,2600]);
}
function start(){
 readCfg();
 if(!document.documentElement){
  var o=new MutationObserver(function(){if(document.documentElement){o.disconnect();begin();}});
  o.observe(document,{childList:true});return;
 }
 begin();
}
window.__aurexDark={
 refresh:function(){pushedCfg=null;begin();if(cfg.on&&!cfg.nativeDark)detect();},
 apply:function(c){if(c&&typeof c==='object'){pushedCfg=c;}begin();if(cfg.on&&!cfg.nativeDark)detect();}
};
document.addEventListener('DOMContentLoaded',function(){if(cfg.light)stripDarkCss();else if(cfg.on&&IS_TOP&&!cfg.nativeDark){detect();if(document.getElementById(ID))queue(document.documentElement,true);}});
window.addEventListener('load',function(){if(cfg.light)stripDarkCss();else if(cfg.on&&IS_TOP){detect();if(document.getElementById(ID))queue(document.documentElement,true);}});
window.addEventListener('popstate',function(){if(cfg.on&&IS_TOP)scheduleChecks([250,1000]);});
window.addEventListener('hashchange',function(){if(cfg.on&&IS_TOP)scheduleChecks([220,850]);});
start();
})();"""
}
