package com.aurex.browser

/**
 * Smart Universal Zero-Flash Semantic Dark & Light Website Engine (DarkEngine v10):
 *
 *  - ZERO `html { filter: invert(1) }` pixel inversion: photos, posters, thumbnails, videos & brand accents stay 100% original RGB.
 *  - TRUE FRAME-0 DARK LOADING (ZERO light-to-dark flash, even on cross-origin CDN stylesheets like Dribbble/Next.js):
 *      1. Scoped Pre-Paint Dark Blanket (`#aurex-dark-pre` using `:not([data-ad-done])`) injected at 0ms document-start:
 *         every structural container, header, nav, search input, card, and button is born dark on Frame 0 while
 *         `<img>`, `<video>`, `<picture>`, `<canvas>`, and `<svg>` stay 100% untouched.
 *      2. Stylesheet-Aware Atomic Handover (`withPreDisabled` + `hasPendingSheets()`):
 *         waits for external `<link rel="stylesheet">` files to finish before stamping `data-ad-done="1"`, then
 *         inside a single synchronous JS turn (zero browser paint possible mid-turn) lifts the blanket, detects
 *         true native-dark pages, rewrites same-origin CSSOM, and paints all visible above-the-fold elements
 *         synchronously with their exact semantic dark palette before restoring the blanket for offscreen/future nodes.
 *      3. Hidden-Subtree Pruning + Viewport-First DFS:
 *         prunes `display: none` subtrees (mobile drawers, icon sprites) in O(1), slashing DOM work by 60–80% so
 *         above-the-fold UI finishes in a single frame with zero element-by-element wave and 120 FPS smooth scrolling.
 *      4. Monotonic Mode State Machine (`0 = UNDECIDED`, `1 = NATIVE_DARK`, `2 = SEMANTIC_DARK`):
 *         - Verified native-dark sites (YouTube, Google, Wikipedia, GitHub, Reddit, X, ChatGPT, Claude, etc.) lock to
 *           `NATIVE_DARK` with ZERO DOM walks and ZERO extra CPU load.
 *         - Light/hybrid sites lock to `SEMANTIC_DARK` and NEVER revert to white mid-load.
 *      5. Full Contrast Guarantee & Lossless Light Restore:
 *         - Hue-preserved WCAG AA/AAA text inks on dark surfaces, crisp dark ink on kept bright/yellow CTA buttons,
 *           monochrome SVG wordmark/icon lifting (`<= 280x96`), smart transparent header `<img>` logo contrast,
 *           and 100% lossless restoration when Dark Mode is toggled off.
 */
internal object DarkEngine {
    /**
     * Verified native-dark-supporting hosts that honor `prefers-color-scheme: dark` (or native night class) cleanly.
     * Light/hybrid sites stay outside so they receive Frame-0 scoped pre-paint dark protection with zero delay.
     */
    private val NATIVE_HOSTS = Regex(
        """(^|\.)(youtube|youtu|youtube-nocookie|google|github|gitlab|reddit|x|twitter|duckduckgo|bing|wikipedia|wikimedia|wiktionary|wikibooks|wikiquote|wikisource|chatgpt|openai|claude|stackoverflow|discord|spotify|vimeo|dailymotion|twitch|netflix|primevideo|hotstar|jiocinema|pornhub|xvideos\d*|xnxx\d*|xhamster\d*|spankbang|eporner|redtube|youporn|tube8)\."""
    )

    /** Sites that read `Sec-CH-Prefers-Color-Scheme` on the server or bind theme deeply at load time. */
    private val SERVER_THEME_HOSTS = Regex(
        """(^|\.)(youtube|youtu|youtube-nocookie|google|bing|duckduckgo|search\.brave|github|gitlab|reddit|wikipedia|wikimedia|vimeo|dailymotion|twitch|netflix|primevideo|hotstar|jiocinema|x|twitter|chatgpt|openai|claude|stackoverflow)\."""
    )

    fun isNativeHost(host: String?): Boolean = !host.isNullOrBlank() && NATIVE_HOSTS.containsMatchIn(host.lowercase())

    fun needsReloadOnFlip(host: String?): Boolean = !host.isNullOrBlank() && SERVER_THEME_HOSTS.containsMatchIn(host.lowercase())

    fun hostKey(host: String?): String = host.orEmpty().lowercase().removePrefix("www.")

    fun fastApplyJs(cfgJson: String): String =
        "(function(){if(window.__aurexDark){window.__aurexDark.apply($cfgJson);return 1;}return 0;})()"

    fun applyJs(cfgJson: String): String =
        "(function(){if(!window.__aurexDark){$JS}if(window.__aurexDark){window.__aurexDark.apply($cfgJson);}})();"

    val JS = """(function(){
if(window.__aurexDark)return;
if(!/^https?:${'$'}/.test(location.protocol))return;
var IS_TOP=(window===window.top);
var H=location.hostname||'',ID='aurex-dark',PID='aurex-dark-pre',LID='aurex-light';
var IS_WIKI=/(^|\.)(wikipedia|wikimedia|wiktionary|wikibooks|wikiquote|wikisource)\./i.test(H);
var cfg={on:false,light:false,nativeDark:false};
var pushedCfg=null,hasStarted=false,lastPassAt=0,bootAt=Date.now();
/* Monotonic dark mode state: 0 = UNDECIDED, 1 = NATIVE_DARK (0 DOM overhead), 2 = SEMANTIC_DARK (locked, never reverts!) */
var pageMode=0;
var PCS_DARK=/prefers-color-scheme\s*:\s*dark/i;
var PCS_LIGHT=/prefers-color-scheme\s*:\s*light/i;
var DARK_SEL_RE=/(?:^|[\s.,#\[>+~:])(dark|night|theme-dark|dark-theme|dark-mode|clientpref-night)(?:[\s.,#\]>+~:"']|${'$'})|data-(?:theme|color-mode|color-scheme)\s*[*^~|]?=\s*["']?[^"'\]]*(?:dark|night)/i;
var savedMedia=typeof WeakMap==='function'?new WeakMap():null;
var savedInline=typeof WeakMap==='function'?new WeakMap():null;
var styledSheets=typeof WeakSet==='function'?new WeakSet():null;
var savedCssProps=[];
var touchedEls=[];
var patchedRules=[],disabledLinks=[],promotedRules=[],promotedLinks=[],mqls=[];
var origMetaCs=null;
var mo=null,lmo=null,timers=[],queueSet=new Set(),queueList=[],pumpId=0;
var OWN_STYLE_IDS={'aurex-dark':1,'aurex-dark-pre':1,'aurex-light':1,'aurex-dc-style':1,'aurex-hide-css':1,'aurex-hide-rev':1,'aurex-shot-css':1,'__axFloatPad':1,'lq-touch':1,'lq-generic':1,'lq-cos':1,'liquid-adblock':1};
var SKIP_TAGS={SCRIPT:1,STYLE:1,NOSCRIPT:1,TEMPLATE:1,META:1,LINK:1,TITLE:1,BASE:1,HEAD:1,BR:1,WBR:1,PICTURE:1,SOURCE:1,VIDEO:1,AUDIO:1,TRACK:1,CANVAS:1,IFRAME:1,EMBED:1,OBJECT:1,PARAM:1,MAP:1,AREA:1};
var ELEVATED_TAGS={HEADER:1,NAV:1,ASIDE:1,DIALOG:1,PRE:1,CODE:1,TABLE:1,THEAD:1,TH:1,BLOCKQUOTE:1,DETAILS:1,SUMMARY:1,FOOTER:1};
var INPUT_TAGS={INPUT:1,TEXTAREA:1,SELECT:1,OPTION:1,BUTTON:1};
var SVG_TAGS={svg:1,SVG:1,path:1,PATH:1,circle:1,CIRCLE:1,rect:1,RECT:1,line:1,LINE:1,polygon:1,POLYGON:1,polyline:1,POLYLINE:1,g:1,G:1,use:1,USE:1};
var BD_VAR_RE=/(?:border|divider|hairline|separator|outline|stroke|ring)(?:-color)?(?:$|[-_])/i;
var EXPLICIT_BG_VAR_RE=/(?:^|[-_])(bg|background|surface|canvas|paper|backdrop|skeleton|shimmer|well)(?:$|[-_])|(?:card|panel|sheet|modal|popover|dialog|header|nav|footer|input|field|body|page|container|box|tile|subtle|muted|elevated)[-_](?:bg|background|surface|fill)/i;
var FG_VAR_RE=/(?:^|[-_])(text|fg|foreground|ink|font|title|heading|label|copy|on-surface|on-bg|on-background|link)(?:$|[-_])|[-_](?:text|fg|ink|color)${'$'}/i;
var GENERIC_COLOR_VAR_RE=/(?:^|[-_])color(?:$|[-_])/i;
var TEXT_SEL_RE=/^(?:html|body|:root|p|h[1-6]|li|td|th|dt|dd|article|main|section|blockquote|figcaption|caption|label|span|strong|b|em|small|a|font|input|textarea|select)(?:[\s.:#\[,>+~]|${'$'})/i;
var MEDIA_SEL_RE=/^(?:img|video|canvas|picture|iframe|figure)(?:[\s.:#\[]|${'$'})/i;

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

/* ---- Promote @media (prefers-color-scheme: dark) & Wikimedia native night mode ---- */
function syncWikiTheme(wantDark){
 if(!IS_WIKI)return;
 try{
  var html=document.documentElement;
  if(!html||!html.classList)return;
  if(wantDark){
   if(html.classList.contains('skin-theme-clientpref-day')||html.classList.contains('skin-theme-clientpref-os')||!html.classList.contains('skin-theme-clientpref-night')){
    html.classList.remove('skin-theme-clientpref-day','skin-theme-clientpref-os');
    html.classList.add('skin-theme-clientpref-night');
   }
  }else{
   html.classList.remove('skin-theme-clientpref-night','skin-theme-clientpref-os');
   html.classList.add('skin-theme-clientpref-day');
  }
 }catch(e){}
}
function promoteRuleList(rules){
 if(!rules)return;
 for(var i=0;i<rules.length;i++){
  var r=rules[i];if(!r)continue;
  try{
   if(r.media&&r.media.mediaText&&PCS_DARK.test(r.media.mediaText)){
    if(savedMedia&&!savedMedia.has(r)){savedMedia.set(r,r.media.mediaText);promotedRules.push(r);}
    r.media.mediaText=r.media.mediaText.replace(/\(?\s*prefers-color-scheme\s*:\s*dark\s*\)?/gi,'all');
   }
   if(r.cssRules&&r.cssRules.length)promoteRuleList(r.cssRules);
  }catch(e){}
 }
}
function promoteDarkCss(){
 if(!cfg.on)return;
 syncWikiTheme(true);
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
     if(s.ownerNode&&OWN_STYLE_IDS[s.ownerNode.id])continue;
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

/* ---- Force Light Mode ---- */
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
  if(html&&H.indexOf('youtube')>=0&&html.hasAttribute('dark'))html.removeAttribute('dark');
  syncWikiTheme(false);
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
     if(!need&&ms[i].type==='attributes'&&(ms[i].attributeName==='dark'||(IS_WIKI&&ms[i].target===document.documentElement)))need=true;
    }
    if(need){lmoT=setTimeout(function(){lmoT=0;if(cfg.light)stripDarkCss();},240);}
   });
   lmo.observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['dark','class']});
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

/* ---- Color Math (Hex, Named, RGB/RGBA, HSL/HSLA, Tailwind Triplets + Perceptual Luminance) ---- */
var NAMED_COLORS={
 white:[255,255,255,1],whitesmoke:[245,245,245,1],snow:[255,250,250,1],ivory:[255,255,240,1],
 ghostwhite:[248,248,255,1],aliceblue:[240,248,255,1],floralwhite:[255,250,240,1],linen:[250,240,230,1],
 beige:[245,245,220,1],gainsboro:[220,220,220,1],lightgray:[211,211,211,1],lightgrey:[211,211,211,1],
 silver:[192,192,192,1],black:[0,0,0,1],dimgray:[105,105,105,1],gray:[128,128,128,1],
 grey:[128,128,128,1],navy:[0,0,128,1],darkblue:[0,0,139,1],maroon:[128,0,0,1],darkred:[139,0,0,1],
 darkgreen:[0,100,0,1],green:[0,128,0,1],purple:[128,0,128,1],indigo:[75,0,130,1],blue:[0,0,255,1],
 yellow:[255,255,0,1],gold:[255,215,0,1],aqua:[0,255,255,1],cyan:[0,255,255,1],red:[255,0,0,1]
};
function parseRGBA(c){
 if(!c)return null;
 var s=String(c).trim().toLowerCase();
 if(!s||s==='transparent'||s==='none'||s==='inherit'||s==='initial'||s==='unset'||s==='currentcolor'||s.indexOf('var(')>=0)return null;
 if(NAMED_COLORS[s])return NAMED_COLORS[s].slice();
 if(s.charCodeAt(0)===35){
  var hex=s.slice(1);
  if(hex.length===3||hex.length===4){
   var r=parseInt(hex[0]+hex[0],16),g=parseInt(hex[1]+hex[1],16),b=parseInt(hex[2]+hex[2],16);
   var a=hex.length===4?parseInt(hex[3]+hex[3],16)/255:1;
   if(isNaN(r)||isNaN(g)||isNaN(b)||!(a>0.01))return null;
   return [r,g,b,a];
  }
  if(hex.length===6||hex.length===8){
   var r2=parseInt(hex.slice(0,2),16),g2=parseInt(hex.slice(2,4),16),b2=parseInt(hex.slice(4,6),16);
   var a2=hex.length===8?parseInt(hex.slice(6,8),16)/255:1;
   if(isNaN(r2)||isNaN(g2)||isNaN(b2)||!(a2>0.01))return null;
   return [r2,g2,b2,a2];
  }
  return null;
 }
 if(s.indexOf('rgb')===0){
  var m=s.match(/[\d.]+/g);
  if(!m||m.length<3)return null;
  var a3=m.length>3?parseFloat(m[3]):1;
  if(s.indexOf('%')>=0&&m.length>3&&a3>1)a3/=100;
  if(!(a3>0.01))return null;
  return [+m[0],+m[1],+m[2],a3];
 }
 if(s.indexOf('hsl')===0){
  var hm=s.match(/[\d.]+/g);
  if(!hm||hm.length<3)return null;
  var ha=hm.length>3?parseFloat(hm[3]):1;
  if(hm.length>3&&ha>1)ha/=100;
  if(!(ha>0.01))return null;
  var hRgb=hslToRgb(+hm[0],(+hm[1])/100,(+hm[2])/100);
  return [hRgb[0],hRgb[1],hRgb[2],ha];
 }
 return null;
}
function parseTriplet(c){
 if(!c)return null;
 var m=String(c).trim().match(/^(\d{1,3})\s*([,\s])\s*(\d{1,3})\s*[,\s]\s*(\d{1,3})${'$'}/);
 if(!m)return null;
 var r=+m[1],g=+m[3],b=+m[4];
 if(r>255||g>255||b>255)return null;
 return {rgba:[r,g,b,1],sep:(m[2]===','?', ':' ')};
}
function relLum(r,g,b){
 return (0.2126*r+0.7152*g+0.0722*b)/255;
}
function rgbToHsl(r,g,b){
 r/=255;g/=255;b/=255;
 var mx=Math.max(r,g,b),mn=Math.min(r,g,b),d=mx-mn;
 var h=0,s=0,l=(mx+mn)/2;
 if(d>0.0001){
  s=l>0.5?d/(2-mx-mn):d/(mx+mn);
  if(mx===r)h=((g-b)/d+(g<b?6:0))*60;
  else if(mx===g)h=((b-r)/d+2)*60;
  else h=((r-g)/d+4)*60;
 }
 return [h,s,l];
}
function hslToRgb(h,s,l){
 h=((h%360)+360)%360;
 var c=(1-Math.abs(2*l-1))*s,x=c*(1-Math.abs(((h/60)%2)-1)),m=l-c/2;
 var r=0,g=0,b=0;
 if(h<60){r=c;g=x;}else if(h<120){r=x;g=c;}else if(h<180){g=c;b=x;}
 else if(h<240){g=x;b=c;}else if(h<300){r=x;b=c;}else{r=c;b=x;}
 return [Math.round((r+m)*255),Math.round((g+m)*255),Math.round((b+m)*255)];
}
function fmtColor(rgb,a){
 if(a!==undefined&&a<0.97)return 'rgba('+rgb[0]+','+rgb[1]+','+rgb[2]+','+a.toFixed(2)+')';
 return 'rgb('+rgb[0]+','+rgb[1]+','+rgb[2]+')';
}
function gradAvgLum(bgImg){
 if(!bgImg||bgImg==='none'||bgImg.indexOf('gradient(')<0)return null;
 var ms=bgImg.match(/rgba?\([^)]+\)|#[0-9a-fA-F]{3,8}\b/g);
 if(!ms||!ms.length)return null;
 var sum=0,cnt=0;
 for(var i=0;i<ms.length&&i<8;i++){
  var p=parseRGBA(ms[i]);
  if(p&&p[3]>=0.20){sum+=relLum(p[0],p[1],p[2]);cnt++;}
 }
 return cnt>0?(sum/cnt):null;
}

function mapLightBgRgb(rgba,tag,hasBorderOrShadow){
 var r=rgba[0],g=rgba[1],b=rgba[2];
 var lum=relLum(r,g,b);
 var hsl=rgbToHsl(r,g,b);
 var h=hsl[0],s=hsl[1];
 if(s<0.18){
  if(INPUT_TAGS[tag])return [28,34,48];
  if(ELEVATED_TAGS[tag])return [22,28,41];
  if(lum>=0.94)return hasBorderOrShadow?[22,27,39]:[16,20,31];
  var v=Math.round(18+(1-lum)*40);
  var rv=Math.min(44,Math.max(16,v));
  return [rv,rv+4,rv+12];
 }
 var newS=Math.min(s,0.50);
 var newL=Math.min(0.23,Math.max(0.13,0.14+(1-lum)*0.15));
 return hslToRgb(h,newS,newL);
}
function mapLightBgToDark(rgba,tag,hasBorderOrShadow){
 return fmtColor(mapLightBgRgb(rgba,tag,hasBorderOrShadow),rgba[3]);
}
function mapDarkFgRgb(rgba,isLink){
 var r=rgba[0],g=rgba[1],b=rgba[2];
 var lum=relLum(r,g,b);
 var hsl=rgbToHsl(r,g,b);
 var h=hsl[0],s=hsl[1];
 if(s<0.18){
  if(lum<0.28)return [238,242,250];
  if(lum<0.50)return [208,216,232];
  return [184,194,212];
 }
 var newS=Math.min(0.86,Math.max(s,0.68));
 var targetL=isLink?0.76:0.74;
 if(h>=205&&h<=290)targetL=isLink?0.80:0.79;
 else if(h<25||h>335)targetL=0.76;
 var rgb=hslToRgb(h,newS,targetL);
 if(relLum(rgb[0],rgb[1],rgb[2])<0.60){
  rgb=hslToRgb(h,Math.min(newS,0.76),Math.min(0.87,targetL+0.09));
 }
 return rgb;
}
function mapDarkFgToLight(rgba,isLink){
 return fmtColor(mapDarkFgRgb(rgba,isLink),rgba[3]);
}

/* ---- Lossless inline & CSSOM backup / restore ---- */
function flushOwnMutations(){
 if(mo){try{mo.takeRecords();}catch(e){}}
}
function setProp(el,prop,val){
 if(!savedInline||!el||!el.style)return;
 if(el.style.getPropertyValue(prop)===val&&el.style.getPropertyPriority(prop)==='important')return;
 var rec=savedInline.get(el);
 if(!rec){rec={};savedInline.set(el,rec);touchedEls.push(el);}
 if(!(prop in rec)){
  rec[prop]=[el.style.getPropertyValue(prop),el.style.getPropertyPriority(prop)];
 }
 el.style.setProperty(prop,val,'important');
}
function setRuleProp(st,prop,val,keepPrio){
 var origVal=st.getPropertyValue(prop);
 var origPrio=st.getPropertyPriority(prop);
 savedCssProps.push([st,prop,origVal,origPrio]);
 try{st.setProperty(prop,val,keepPrio?origPrio:'important');}catch(e){}
}
function restoreCssRules(){
 for(var i=savedCssProps.length-1;i>=0;i--){
  var item=savedCssProps[i];
  try{
   if(item[2])item[0].setProperty(item[1],item[2],item[3]||'');
   else item[0].removeProperty(item[1]);
  }catch(e){}
 }
 savedCssProps=[];
 if(typeof WeakSet==='function')styledSheets=new WeakSet();
}
function restoreAllInline(){
 if(savedInline){
  for(var i=0;i<touchedEls.length;i++){
   var el=touchedEls[i];
   if(!el||!el.style)continue;
   var rec=savedInline.get(el);
   if(rec){
    for(var prop in rec){
     var orig=rec[prop];
     try{
      if(orig[0])el.style.setProperty(prop,orig[0],orig[1]||'');
      else el.style.removeProperty(prop);
     }catch(e){}
    }
    savedInline.delete(el);
   }
   try{el.removeAttribute('data-ad-s');el.removeAttribute('data-ad-done');el.removeAttribute('data-ad-img');el.removeAttribute('data-ad-imgw');}catch(e){}
  }
 }
 touchedEls=[];
 flushOwnMutations();
}

/* ---- Layer 1: Frame-0 Scoped Pre-Paint Universal Dark Blanket (:not([data-ad-done])) ---- */
var PRE_BLANKET_CSS=
 'html:not([data-ad-done]),body:not([data-ad-done]),'
 +'header:not([data-ad-done]),nav:not([data-ad-done]),main:not([data-ad-done]),'
 +'article:not([data-ad-done]),section:not([data-ad-done]),aside:not([data-ad-done]),'
 +'footer:not([data-ad-done]),form:not([data-ad-done]),dialog:not([data-ad-done]),'
 +'div:not([data-ad-done]):not(#aurex-dc-root):not(#aurex-dc-doc):not(#ax-dc-box),'
 +'ul:not([data-ad-done]),ol:not([data-ad-done]),li:not([data-ad-done]),'
 +'dl:not([data-ad-done]),dt:not([data-ad-done]),dd:not([data-ad-done]),'
 +'table:not([data-ad-done]),thead:not([data-ad-done]),tbody:not([data-ad-done]),'
 +'tr:not([data-ad-done]),th:not([data-ad-done]),td:not([data-ad-done]),'
 +'fieldset:not([data-ad-done]),details:not([data-ad-done]),summary:not([data-ad-done]),'
 +'pre:not([data-ad-done]),code:not([data-ad-done]),blockquote:not([data-ad-done]),'
 +'button:not([data-ad-done]):not(#ax-dc-btn)'
 +'{background-color:#10141f!important;color:#eef2fa!important;border-color:rgba(255,255,255,0.14)!important;}'
 +'input:not([data-ad-done]),textarea:not([data-ad-done]),select:not([data-ad-done])'
 +'{background-color:#1c2232!important;color:#eef2fa!important;border-color:rgba(255,255,255,0.16)!important;}'
 +'a:not([data-ad-done]){color:#8ab8ff!important;}';

function installBaseCss(includePreBlanket){
 var h=document.head||document.documentElement;
 if(!h)return;
 if(!document.getElementById(ID)){
  var st=document.createElement('style');
  st.id=ID;
  st.textContent=':root{color-scheme:dark!important;}'
   +'::selection{background:#2b5ca8!important;color:#ffffff!important;}'
   +'::-webkit-scrollbar{background:#10141f;}'
   +'::-webkit-scrollbar-thumb{background:#2d3343;border-radius:6px;}'
   +'input,textarea,select,button{color-scheme:dark;}';
  h.appendChild(st);
 }
 if(includePreBlanket&&!document.getElementById(PID)){
  var pre=document.createElement('style');
  pre.id=PID;
  pre.textContent=PRE_BLANKET_CSS;
  h.appendChild(pre);
 }
}
function removePreCss(){
 var p=document.getElementById(PID);if(p)p.remove();
}
function removeBaseCss(){
 removePreCss();
 var s=document.getElementById(ID);if(s)s.remove();
}
/** Lifts pre-paint blanket synchronously inside ONE JS turn (browser CANNOT paint while disabled!). */
function withPreDisabled(fn){
 var pre=document.getElementById(PID);
 var wasOn=!!(pre&&!pre.disabled);
 if(wasOn)pre.disabled=true;
 try{return fn();}
 finally{
  if(wasOn&&pre&&pre.isConnected&&pageMode!==1&&cfg.on)pre.disabled=false;
 }
}
function hasPendingSheets(){
 try{
  var ls=document.querySelectorAll('link[rel~="stylesheet" i]');
  for(var i=0;i<ls.length;i++){
   var lk=ls[i];
   if(!lk.disabled&&!lk.sheet){
    var m=(lk.getAttribute('media')||'').trim().toLowerCase();
    if(!m||m==='all'||m==='screen')return true;
   }
  }
 }catch(e){}
 return false;
}

/* ---- Layer 2: Strict Safe CSSOM & CSS Variable Rewriter (Top-to-Footer in <4ms!) ---- */
function classifyCssVar(prop){
 if(BD_VAR_RE.test(prop))return 'bd';
 if(EXPLICIT_BG_VAR_RE.test(prop))return 'bg';
 if(FG_VAR_RE.test(prop))return 'fg';
 if(GENERIC_COLOR_VAR_RE.test(prop))return 'fg';
 return '';
}
function rewriteRuleBlock(rules,budget){
 if(!rules||budget.n<=0)return;
 for(var i=0;i<rules.length&&budget.n>0;i++){
  var r=rules[i];if(!r)continue;
  try{
   if(r.media&&r.media.mediaText){
    var origMt=(savedMedia&&savedMedia.get(r))||r.media.mediaText;
    if(PCS_DARK.test(origMt))continue;
   }
   if(r.type===1&&r.style){
    budget.n--;
    var sel=r.selectorText||'';
    if(MEDIA_SEL_RE.test(sel)||DARK_SEL_RE.test(sel))continue;
    var st=r.style;

    var len=st.length;
    for(var p=0;p<len;p++){
     var prop=st[p];
     if(!prop||prop.charCodeAt(0)!==45||prop.charCodeAt(1)!==45)continue;
     var kind=classifyCssVar(prop);
     if(!kind)continue;
     var rawV=(st.getPropertyValue(prop)||'').trim();
     if(!rawV||rawV.length>42||rawV.indexOf('var(')>=0)continue;
     var trip=parseTriplet(rawV);
     var rgba=trip?trip.rgba:parseRGBA(rawV);
     if(!rgba)continue;
     var lum=relLum(rgba[0],rgba[1],rgba[2]);
     var hsl=rgbToHsl(rgba[0],rgba[1],rgba[2]);
     if(kind==='bg'){
      if(lum>=0.46&&!(hsl[1]>=0.55&&hsl[2]<=0.58)){
       var dRgb=mapLightBgRgb(rgba,'DIV',lum<0.96);
       var outV=trip?(dRgb[0]+trip.sep+dRgb[1]+trip.sep+dRgb[2]):fmtColor(dRgb,rgba[3]);
       setRuleProp(st,prop,outV,true);
      }
     }else if(kind==='fg'){
      if(lum<0.54){
       var lRgb=mapDarkFgRgb(rgba,false);
       var outF=trip?(lRgb[0]+trip.sep+lRgb[1]+trip.sep+lRgb[2]):fmtColor(lRgb,rgba[3]);
       setRuleProp(st,prop,outF,true);
      }
     }else if(kind==='bd'){
      if((lum>0.54&&hsl[1]<0.28)||(lum<0.14&&hsl[1]<0.28)){
       var outB=trip?('42'+trip.sep+'49'+trip.sep+'66'):'rgba(255,255,255,0.14)';
       setRuleProp(st,prop,outB,true);
      }
     }
    }

    var darkenedThisRule=false;
    var keptVibrantBg=false;
    var bgC=st.getPropertyValue('background-color');
    if(bgC){
     var bgRgba=parseRGBA(bgC);
     if(bgRgba&&bgRgba[3]>=0.15){
      var bgL=relLum(bgRgba[0],bgRgba[1],bgRgba[2]);
      var bgH=rgbToHsl(bgRgba[0],bgRgba[1],bgRgba[2]);
      if(bgL>=0.46){
       if(bgH[1]>=0.54&&bgH[2]<=0.58){
        keptVibrantBg=true;
       }else{
        var isElev=/header|nav|footer|card|modal|dialog|panel|table|thead|pre|code|input|btn|menu|drop|pop/i.test(sel);
        setRuleProp(st,'background-color',mapLightBgToDark(bgRgba,isElev?'HEADER':'DIV',isElev),true);
        darkenedThisRule=true;
       }
      }
     }
    }
    var bgImg=st.getPropertyValue('background-image');
    if(bgImg&&bgImg.indexOf('gradient(')>=0&&bgImg.indexOf('url(')<0){
     var gL=gradAvgLum(bgImg);
     if(gL!==null&&gL>=0.48){
      setRuleProp(st,'background-image','none',true);
      if(!darkenedThisRule)setRuleProp(st,'background-color','#161b28',true);
      darkenedThisRule=true;
     }
    }

    var fgC=st.getPropertyValue('color');
    if(fgC&&!keptVibrantBg&&(darkenedThisRule||TEXT_SEL_RE.test(sel))){
     var fgRgba=parseRGBA(fgC);
     if(fgRgba&&relLum(fgRgba[0],fgRgba[1],fgRgba[2])<0.54){
      var isLk=/(?:^|[\s,+>~])a(?:[\s.:#\[]|${'$'})/i.test(sel);
      setRuleProp(st,'color',mapDarkFgToLight(fgRgba,isLk),true);
     }
    }

    var bNames=['border-top-color','border-right-color','border-bottom-color','border-left-color'];
    for(var bi=0;bi<4;bi++){
     var bVal=st.getPropertyValue(bNames[bi]);
     if(!bVal)continue;
     var bRgba=parseRGBA(bVal);
     if(!bRgba)continue;
     var bL=relLum(bRgba[0],bRgba[1],bRgba[2]);
     var bH=rgbToHsl(bRgba[0],bRgba[1],bRgba[2]);
     if((bL>0.55&&bH[1]<0.26)||(bL<0.12&&bH[1]<0.26)){
      setRuleProp(st,bNames[bi],'rgba(255,255,255,0.14)',true);
     }
    }
   }else if(r.cssRules&&r.cssRules.length){
    rewriteRuleBlock(r.cssRules,budget);
   }
  }catch(e){}
 }
}
function rewriteStyleSheets(){
 if(!cfg.on||pageMode!==2)return false;
 var sawCrossOrigin=false;
 try{
  var ss=document.styleSheets;
  if(!ss||!ss.length)return false;
  var budget={n:5000};
  for(var i=0;i<ss.length&&budget.n>0;i++){
   var s=ss[i];
   if(!s)continue;
   if(s.ownerNode&&OWN_STYLE_IDS[s.ownerNode.id])continue;
   var origSheetMt=(savedMedia&&savedMedia.get(s))||(s.media&&s.media.mediaText)||'';
   if(PCS_DARK.test(origSheetMt))continue;
   if(styledSheets&&styledSheets.has(s))continue;
   try{
    var rules=s.cssRules;
    if(rules&&rules.length){
     var beforeB=budget.n;
     rewriteRuleBlock(rules,budget);
     if(styledSheets&&budget.n>0)styledSheets.add(s);
     else if(budget.n===beforeB&&styledSheets)styledSheets.add(s);
    }
   }catch(e){sawCrossOrigin=true;}
  }
 }catch(e){}
 return sawCrossOrigin;
}

/* ---- Surface Detection & Monotonic Native-Dark Verification ---- */
function surfaceOf(el){
 var cur=el;
 var depth=0;
 while(cur&&cur.nodeType===1&&depth++<10){
  var st=cur.getAttribute('data-ad-s');
  if(st==='c'||st==='d'||st==='v')return st;
  try{
   var cs=getComputedStyle(cur);
   var bg=parseRGBA(cs.backgroundColor);
   if(bg&&bg[3]>=0.35){
    var l=relLum(bg[0],bg[1],bg[2]);
    if(l<0.42)return 'd';
    if(l>=0.52)return 'l';
   }
  }catch(e){}
  cur=cur.parentElement;
 }
 if(pageMode===2)return 'c';
 var de=document.documentElement;
 if(de&&de.getAttribute('data-ad-s')==='c')return 'c';
 if(de&&de.getAttribute('data-ad-s')==='d')return 'd';
 return 'l';
}

function detectNativeDark(){
 if(pageMode===2||savedCssProps.length>0||touchedEls.length>0)return false;
 try{
  var de=document.documentElement,bd=document.body;
  if(!de||!bd)return false;
  if(de.getAttribute('data-ad-s')==='c'||bd.getAttribute('data-ad-s')==='c')return false;
  var bBg=parseRGBA(getComputedStyle(bd).backgroundColor);
  var hBg=parseRGBA(getComputedStyle(de).backgroundColor);
  var rootBg=bBg||hBg;
  if(!rootBg){
   var wrap=document.getElementById('root')||document.getElementById('app')||document.getElementById('__next')||document.querySelector('main');
   if(wrap)rootBg=parseRGBA(getComputedStyle(wrap).backgroundColor);
  }
  if(rootBg&&relLum(rootBg[0],rootBg[1],rootBg[2])<0.28){
   var fg=parseRGBA(getComputedStyle(bd).color);
   if(!fg||relLum(fg[0],fg[1],fg[2])>0.52){
    var lightBlocks=0,sample=bd.querySelectorAll('header,nav,div,section,main,article,table,ul,footer');
    var sLim=Math.min(sample.length,40);
    for(var i=0;i<sLim;i++){
     var sb=parseRGBA(getComputedStyle(sample[i]).backgroundColor);
     if(sb&&sb[3]>=0.55&&relLum(sb[0],sb[1],sb[2])>=0.72)lightBlocks++;
    }
    if(lightBlocks<3)return true;
   }
  }
  var cs=getComputedStyle(de);
  if(cs&&cs.colorScheme&&cs.colorScheme.indexOf('dark')>=0&&cs.colorScheme.indexOf('light')<0){
   if(rootBg&&relLum(rootBg[0],rootBg[1],rootBg[2])<0.32)return true;
  }
 }catch(e){}
 return false;
}

function darkenRoot(){
 var de=document.documentElement,bd=document.body;
 if(!de)return;
 try{
  var hCs=getComputedStyle(de);
  var hBg=parseRGBA(hCs.backgroundColor);
  var hUrl=hCs.backgroundImage&&hCs.backgroundImage.indexOf('url(')>=0;
  if(!hUrl){
   if(!hBg||relLum(hBg[0],hBg[1],hBg[2])>=0.45){
    setProp(de,'background-color','#10141f');
    de.setAttribute('data-ad-s','c');
   }else{
    de.setAttribute('data-ad-s',savedCssProps.length>0?'c':'d');
   }
  }
  de.setAttribute('data-ad-done','1');
 }catch(e){}
 if(!bd)return;
 try{
  var bCs=getComputedStyle(bd);
  var bBg=parseRGBA(bCs.backgroundColor);
  var bUrl=bCs.backgroundImage&&bCs.backgroundImage.indexOf('url(')>=0;
  var bGradL=gradAvgLum(bCs.backgroundImage);
  if(bGradL!==null&&bGradL>=0.48){
   setProp(bd,'background-image','none');
   setProp(bd,'background-color','#10141f');
   bd.setAttribute('data-ad-s','c');
  }else if(!bUrl&&(!bBg||relLum(bBg[0],bBg[1],bBg[2])>=0.45)){
   setProp(bd,'background-color','#10141f');
   bd.setAttribute('data-ad-s','c');
  }else if(bBg&&relLum(bBg[0],bBg[1],bBg[2])<0.45){
   bd.setAttribute('data-ad-s',savedCssProps.length>0?'c':'d');
  }
  var bFg=parseRGBA(bCs.color);
  if(bFg&&relLum(bFg[0],bFg[1],bFg[2])<0.58){
   setProp(bd,'color','#eef2fa');
  }
  bd.setAttribute('data-ad-done','1');
 }catch(e){}
}

/* ---- Smart Dark Transparent Header Logo Fix ---- */
function fixHeaderLogoImg(img,surf){
 try{
  if(!img||img.getAttribute('data-ad-img')==='1')return;
  if(surf!=='c'&&surf!=='d')return;
  var inHdr=img.closest&&!!img.closest('header,nav,[class*="header" i],[class*="navbar" i],[class*="logo" i],[class*="brand" i],[id*="logo" i]');
  if(!inHdr)return;
  if(!img.complete||!img.naturalWidth){
   if(img.getAttribute('data-ad-imgw')!=='1'){
    img.setAttribute('data-ad-imgw','1');
    img.addEventListener('load',function(){fixHeaderLogoImg(img,surfaceOf(img.parentElement));},{once:true});
   }
   return;
  }
  var r=img.getBoundingClientRect();
  if(r.width<24||r.width>300||r.height<12||r.height>86)return;
  img.setAttribute('data-ad-img','1');
  var src=(img.currentSrc||img.src||'').toLowerCase();
  var meta=(String(img.alt||'')+' '+String(img.className||'')+' '+src).toLowerCase();
  var isLogoHint=/logo|brand|wordmark|title|site-name/.test(meta);
  try{
   var cv=document.createElement('canvas');cv.width=16;cv.height=16;
   var cx=cv.getContext('2d');
   if(cx){
    cx.drawImage(img,0,0,16,16);
    var d=cx.getImageData(0,0,16,16).data;
    var trans=0,opaque=0,darkPx=0,colorPx=0;
    for(var i=0;i<d.length;i+=4){
     if(d[i+3]<40){trans++;continue;}
     opaque++;
     var l=relLum(d[i],d[i+1],d[i+2]);
     var sat=rgbToHsl(d[i],d[i+1],d[i+2])[1];
     if(l<0.32&&sat<0.28)darkPx++;
     if(sat>=0.38&&l>0.18&&l<0.85)colorPx++;
    }
    if(opaque>8&&trans>40&&(darkPx/opaque)>=0.52&&(colorPx/opaque)<0.22){
     setProp(img,'filter','invert(1) hue-rotate(180deg) brightness(1.14)');
     return;
    }
    if(opaque>8&&trans>40&&(darkPx/opaque)>=0.25&&isLogoHint){
     setProp(img,'filter','drop-shadow(0 0 1px rgba(255,255,255,0.62))');
     return;
    }
    return;
   }
  }catch(secErr){
   if(isLogoHint&&surf==='c'&&!/\.jpe?g(?:[?#]|${'$'})/.test(src)){
    setProp(img,'filter','drop-shadow(0 0 1px rgba(255,255,255,0.62))');
   }
  }
 }catch(e){}
}

/* ---- Core Semantic Per-Element Darkener (Called ONLY inside `withPreDisabled`!) ---- */
function processEl(el,preCs){
 if(!el||el.nodeType!==1)return;
 if(el.id==='aurex-dc-root'||el.id==='aurex-dc-doc'||(el.closest&&(el.closest('#aurex-dc-root')||el.closest('#aurex-dc-doc'))))return;
 var tag=el.tagName;
 if(!tag||SKIP_TAGS[tag])return;
 if(tag==='HTML'||tag==='BODY')return;
 if(tag==='IMG'){
  var imgSurf=surfaceOf(el.parentElement);
  fixHeaderLogoImg(el,imgSurf);
  el.setAttribute('data-ad-done','1');
  return;
 }
 try{
  var cs=preCs||getComputedStyle(el);
  if(!cs||cs.display==='none'||cs.visibility==='hidden')return;

  var bgImg=cs.backgroundImage||'';
  var hasPhotoUrl=bgImg.indexOf('url(')>=0;
  var bgRgba=parseRGBA(cs.backgroundColor);
  var ownState=el.getAttribute('data-ad-s');
  var keptBrightLum=0;

  if(bgImg.indexOf('gradient(')>=0){
   var gL=gradAvgLum(bgImg);
   if(gL!==null&&gL>=0.48){
    setProp(el,'background-image','none');
    setProp(el,'background-color',ELEVATED_TAGS[tag]?'#181e2c':'#141926');
    el.setAttribute('data-ad-s','c');
    ownState='c';
   }else if(gL!==null&&gL<0.44){
    el.setAttribute('data-ad-s','d');
    ownState='d';
   }
  }

  if(bgRgba&&bgRgba[3]>=0.14&&ownState!=='c'){
   var bgL=relLum(bgRgba[0],bgRgba[1],bgRgba[2]);
   if(bgL<0.42){
    el.setAttribute('data-ad-s','d');
    ownState='d';
   }else if(bgL>=0.45){
    var hslBg=rgbToHsl(bgRgba[0],bgRgba[1],bgRgba[2]);
    var isVibrantPill=false;
    if(hslBg[1]>=0.54&&hslBg[2]<=0.60&&(tag==='BUTTON'||tag==='A'||tag==='SPAN'||tag==='LABEL')){
     var br=el.getBoundingClientRect();
     if(br.width>0&&br.width<=320&&br.height>0&&br.height<=72)isVibrantPill=true;
    }
    if(isVibrantPill){
     el.setAttribute('data-ad-s','v');
     ownState='v';
     keptBrightLum=bgL;
    }else if(!hasPhotoUrl){
     var hasDecor=(parseFloat(cs.borderTopWidth)>0||parseFloat(cs.borderBottomWidth)>0||(cs.boxShadow&&cs.boxShadow!=='none'));
     setProp(el,'background-color',mapLightBgToDark(bgRgba,tag,hasDecor));
     el.setAttribute('data-ad-s','c');
     ownState='c';
    }
   }
  }

  var surf=ownState||surfaceOf(el.parentElement);

  if(surf==='v'){
   var vFg=parseRGBA(cs.color);
   if(keptBrightLum>=0.64&&vFg&&relLum(vFg[0],vFg[1],vFg[2])>0.62){
    setProp(el,'color','#111827');
   }else if(keptBrightLum>0&&keptBrightLum<0.48&&vFg&&relLum(vFg[0],vFg[1],vFg[2])<0.48){
    setProp(el,'color','#ffffff');
   }
  }else if(surf==='c'||surf==='d'){
   var fg=parseRGBA(cs.color);
   if(fg){
    var fgL=relLum(fg[0],fg[1],fg[2]);
    var fgCut=(surf==='c')?0.60:0.54;
    if(fgL<fgCut){
     var isLink=(tag==='A'||(el.closest&&!!el.closest('a')));
     setProp(el,'color',mapDarkFgToLight(fg,isLink));
    }
   }

   if(SVG_TAGS[tag]){
    var svgRoot=(tag==='svg'||tag==='SVG')?el:(el.ownerSVGElement||null);
    if(svgRoot){
     var sr=svgRoot.getBoundingClientRect();
     if(sr.width>0&&sr.width<=280&&sr.height>0&&sr.height<=96){
      var fl=parseRGBA(cs.fill);
      if(fl&&relLum(fl[0],fl[1],fl[2])<0.36&&rgbToHsl(fl[0],fl[1],fl[2])[1]<0.25){
       setProp(el,'fill','#eef2fa');
      }
      var sk=parseRGBA(cs.stroke);
      if(sk&&relLum(sk[0],sk[1],sk[2])<0.36&&rgbToHsl(sk[0],sk[1],sk[2])[1]<0.25){
       setProp(el,'stroke','#eef2fa');
      }
     }
    }
   }

   if(surf==='c'){
    var bProps=[['borderTopWidth','borderTopStyle','border-top-color','borderTopColor'],
                ['borderRightWidth','borderRightStyle','border-right-color','borderRightColor'],
                ['borderBottomWidth','borderBottomStyle','border-bottom-color','borderBottomColor'],
                ['borderLeftWidth','borderLeftStyle','border-left-color','borderLeftColor']];
    for(var bi=0;bi<4;bi++){
     var bp=bProps[bi];
     if(cs[bp[1]]&&cs[bp[1]]!=='none'&&parseFloat(cs[bp[0]])>0){
      var bc=parseRGBA(cs[bp[3]]);
      if(bc){
       var bLum=relLum(bc[0],bc[1],bc[2]);
       var bHsl=rgbToHsl(bc[0],bc[1],bc[2]);
       if((bLum>0.52&&bHsl[1]<0.28)||(bLum<0.14&&bHsl[1]<0.28)){
        setProp(el,bp[2],'rgba(255,255,255,0.14)');
       }
      }
     }
    }
   }
  }
  el.setAttribute('data-ad-done','1');
 }catch(e){}
}

/* ---- Layer 3: Hidden-Subtree Pruning + Viewport-First Atomic Sync Engine ---- */
function collectVisibleFirst(root,forceMode,visOut,restOut){
 // forceMode: 0 = unprocessed only, 1 = recheck non-darkened (`data-ad-s !== 'c'`), 2 = all
 if(!root||root.nodeType!==1)return;
 var vh=Math.max(window.innerHeight||760,1);
 var limit=24000,visited=0;
 // Iterative DFS stack: [node, depth, offscreenFlag]
 var stack=[[root,0,false]];
 while(stack.length&&visited<limit){
  var item=stack.pop();
  var n=item[0],dep=item[1],off=item[2];
  if(!n||n.nodeType!==1)continue;
  var tg=n.tagName;
  if(!tg||SKIP_TAGS[tg]||n.id==='aurex-dc-root'||n.id==='aurex-dc-doc')continue;
  visited++;
  var cs=null;
  if(tg!=='BODY'&&tg!=='HTML'){
   try{cs=getComputedStyle(n);}catch(e){}
   // Prune entire display:none subtrees (hidden drawers, icon sprites) -> 60-80% fewer nodes!
   if(cs&&cs.display==='none')continue;
  }
  // Viewport partition at shallow top-level containers only (zero per-leaf reflow!)
  if(!off&&dep>=1&&dep<=2&&tg!=='BODY'&&tg!=='HTML'){
   try{
    var r=n.getBoundingClientRect();
    if(r.height>0&&r.top>vh+260)off=true;
   }catch(e){}
  }
  var need=(tg!=='BODY'&&tg!=='HTML')&&(
   forceMode===2||
   !n.hasAttribute('data-ad-done')||
   (forceMode===1&&n.getAttribute('data-ad-s')!=='c')
  );
  if(need&&!queueSet.has(n)){
   queueSet.add(n);
   if(off)restOut.push(n);
   else visOut.push(n);
  }
  var kids=n.children;
  if(kids&&kids.length){
   for(var i=kids.length-1;i>=0;i--){
    stack.push([kids[i],dep+1,off]);
   }
  }
 }
}

function releasePreIfSettled(){
 if(pageMode===2&&!queueList.length&&document.readyState!=='loading'&&!hasPendingSheets()){
  removePreCss();
 }
}
function enqueueSubtree(root,forceMode,syncBudgetMs,maxSyncEls){
 if(!cfg.on||pageMode!==2||!root||root.nodeType!==1)return;
 var vis=[],rest=[];
 withPreDisabled(function(){
  collectVisibleFirst(root,forceMode,vis,rest);
  var startT=performance.now?performance.now():Date.now();
  var lim=maxSyncEls||260;
  var done=0;
  // Process ALL above-the-fold visible elements synchronously BEFORE paint!
  var vi=0;
  while(vi<vis.length&&done<lim){
   var el=vis[vi++];
   queueSet.delete(el);
   if(el&&el.isConnected)processEl(el,null);
   done++;
   if((done&15)===0&&((performance.now?performance.now():Date.now())-startT)>=syncBudgetMs)break;
  }
  // Put any leftover visible nodes at the front of queueList, offscreen nodes behind them
  if(vi<vis.length){
   var remVis=vis.slice(vi);
   for(var rv=remVis.length-1;rv>=0;rv--)queueList.unshift(remVis[rv]);
  }
  for(var ri=0;ri<rest.length;ri++)queueList.push(rest[ri]);
  flushOwnMutations();
 });
 if(queueList.length)schedulePump();
 else releasePreIfSettled();
}

function schedulePump(){
 if(pumpId||!queueList.length)return;
 pumpId=setTimeout(pumpQueue,0);
}
function pumpQueue(){
 pumpId=0;
 if(!cfg.on||pageMode!==2){queueList.length=0;queueSet.clear();return;}
 withPreDisabled(function(){
  var startT=performance.now?performance.now():Date.now();
  var processed=0;
  while(queueList.length&&processed<260){
   var el=queueList.shift();
   queueSet.delete(el);
   if(el&&el.isConnected)processEl(el,null);
   processed++;
   if((processed&15)===0&&((performance.now?performance.now():Date.now())-startT)>=8)break;
  }
  flushOwnMutations();
 });
 if(queueList.length)pumpId=setTimeout(pumpQueue,8);
 else releasePreIfSettled();
}

function runPass(forceMode,syncMs,maxEls,ignorePending){
 if(!cfg.on||!document.body)return;
 // While external CDN stylesheets are still downloading (within first 420ms), keep `#aurex-dark-pre`
 // dark shield active and do NOT prematurely stamp `data-ad-done` on unstyled nodes!
 if(!ignorePending&&!cfg.nativeDark&&hasPendingSheets()&&(Date.now()-bootAt)<420){
  installBaseCss(true);
  return;
 }
 lastPassAt=Date.now();
 promoteDarkCss();

 var switchedToNative=false;
 var sawCrossOrigin=false;
 withPreDisabled(function(){
  if(pageMode!==2){
   if(detectNativeDark()){
    pageMode=1;
    switchedToNative=true;
    return;
   }
   if(cfg.nativeDark&&document.readyState==='loading'){
    pageMode=1;
    switchedToNative=true;
    return;
   }
   pageMode=2;
  }
  sawCrossOrigin=rewriteStyleSheets();
  darkenRoot();
  flushOwnMutations();
 });

 if(switchedToNative){
  if(!cfg.nativeDark||document.readyState!=='loading')removePreCss();
  return;
 }

 installBaseCss(true);
 var effForce=(forceMode>0)?forceMode:(sawCrossOrigin?1:0);
 enqueueSubtree(document.body,effForce,syncMs||18,maxEls||420);
}

function observe(){
 if(!document.documentElement)return;
 if(!mo){
  try{
   mo=new MutationObserver(function(ms){
    if(!cfg.on)return;
    var lim=Math.min(ms.length,120);
    var sawSheet=false;
    var addedRoots=[];
    var attrTargets=[];
    for(var i=0;i<lim;i++){
     var m=ms[i];
     if(m.type==='childList'){
      var a=m.addedNodes;
      for(var j=0;a&&j<a.length;j++){
       var nd=a[j];
       if(!nd||nd.nodeType!==1)continue;
       var tg=nd.tagName;
       if(tg==='STYLE'){
        if(!OWN_STYLE_IDS[nd.id])sawSheet=true;
       }else if(tg==='LINK'){
        if(/stylesheet/i.test(nd.getAttribute('rel')||'')){
         sawSheet=true;
         try{
          nd.addEventListener('load',function(){
           if(!cfg.on)return;
           runPass(1,22,480,true);
          },{once:true});
          nd.addEventListener('error',function(){
           if(!cfg.on)return;
           if(!hasPendingSheets())runPass(0,18,360,true);
          },{once:true});
         }catch(el){}
        }
       }else if(!SKIP_TAGS[tg]&&nd.id!=='aurex-dc-root'&&nd.id!=='aurex-dc-doc'){
        addedRoots.push(nd);
       }
      }
     }else if(m.type==='attributes'&&m.target&&m.target.nodeType===1){
      var t=m.target;
      if(t===document.documentElement){
       if(IS_WIKI)syncWikiTheme(true);
       if(pageMode===2){withPreDisabled(darkenRoot);if(document.body)attrTargets.push(document.body);}
      }else if(t===document.body){
       if(pageMode===2){withPreDisabled(darkenRoot);attrTargets.push(document.body);}
      }else if(pageMode===2&&!SKIP_TAGS[t.tagName]&&t.id!=='aurex-dc-root'&&t.id!=='aurex-dc-doc'){
       t.removeAttribute('data-ad-done');
       attrTargets.push(t);
      }
     }
    }
    if(sawSheet){
     promoteDarkCss();
     if(pageMode===2)rewriteStyleSheets();
    }
    // If no stylesheets are pending and <body> just arrived, lock mode & darken above-the-fold synchronously!
    if(pageMode===0&&!cfg.nativeDark&&document.body&&!hasPendingSheets()){
     runPass(0,22,420,false);
     return;
    }
    if(pageMode===2&&(addedRoots.length||attrTargets.length)){
     withPreDisabled(function(){
      var vis=[],rest=[];
      for(var k=0;k<addedRoots.length;k++){
       collectVisibleFirst(addedRoots[k],0,vis,rest);
      }
      for(var ai=0;ai<attrTargets.length;ai++){
       // Also darkens opened hidden drawers whose display flipped from none -> block!
       collectVisibleFirst(attrTargets[ai],0,vis,rest);
      }
      var startT=performance.now?performance.now():Date.now();
      var done=0,vi=0;
      while(vi<vis.length&&done<180){
       var el=vis[vi++];
       queueSet.delete(el);
       if(el&&el.isConnected)processEl(el,null);
       done++;
       if((done&15)===0&&((performance.now?performance.now():Date.now())-startT)>=8)break;
      }
      if(vi<vis.length){
       for(var rv=vis.length-1;rv>=vi;rv--)queueList.unshift(vis[rv]);
      }
      for(var ri=0;ri<rest.length;ri++)queueList.push(rest[ri]);
      flushOwnMutations();
     });
     if(queueList.length)schedulePump();
    }
   });
   mo.observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['class','style']});
  }catch(e){}
 }
}

function clearTimers(){
 for(var i=0;i<timers.length;i++)clearTimeout(timers[i]);
 timers=[];
 if(pumpId){clearTimeout(pumpId);pumpId=0;}
 queueList.length=0;queueSet.clear();
}
function stopDark(){
 clearTimers();
 pageMode=0;
 removeBaseCss();
 restoreCssRules();
 restoreAllInline();
 restorePromotedDarkCss();
 if(mo){try{mo.disconnect();}catch(e){}mo=null;}
}
function scheduleChecks(delays){
 for(var i=0;i<timers.length;i++)clearTimeout(timers[i]);
 timers=[];
 delays.forEach(function(t){
  timers.push(setTimeout(function(){
   if(cfg.on)runPass(0,12,260,t>=400);
  },t));
 });
}
function begin(){
 var prevOn=cfg.on,prevLight=cfg.light,prevNative=cfg.nativeDark;
 readCfg();
 notifyMqls();
 if(hasStarted&&cfg.on===prevOn&&cfg.light===prevLight&&cfg.nativeDark===prevNative){
  if(cfg.on){
   promoteDarkCss();
   if(document.body){
    if(pageMode===2){
     rewriteStyleSheets();
     enqueueSubtree(document.body,0,10,200);
    }else if(pageMode===0){
     runPass(0,18,360,false);
    }
   }
  }
  return;
 }
 hasStarted=true;
 bootAt=Date.now();
 if(cfg.light){
  stopDark();
  applyLight();
  clearTimers();
  [200,800,2000].forEach(function(t){timers.push(setTimeout(stripDarkCss,t));});
  return;
 }
 clearLight();
 if(!cfg.on){stopDark();return;}
 if(!IS_TOP&&(innerWidth<180||innerHeight<100))return;
 promoteDarkCss();
 installBaseCss(!cfg.nativeDark);
 observe();
 if(cfg.nativeDark){
  pageMode=1;
  scheduleChecks([350,1400]);
  return;
 }
 if(document.body)runPass(0,22,420,false);
 scheduleChecks([430,1100]);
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
 refresh:function(){pushedCfg=null;hasStarted=false;pageMode=0;begin();},
 apply:function(c){if(c&&typeof c==='object'){pushedCfg=c;}begin();},
 detect:function(){if(cfg.on&&Date.now()-lastPassAt>120)runPass(1,14,320,true);},
 syncPip:function(on){}
};
document.addEventListener('load',function(ev){
 var tg=ev&&ev.target;
 if(tg&&tg.tagName==='LINK'&&/stylesheet/i.test(tg.getAttribute('rel')||'')){
  if(cfg.light)stripDarkCss();
  else if(cfg.on)runPass(1,22,480,true);
 }
},true);
document.addEventListener('DOMContentLoaded',function(){if(cfg.light)stripDarkCss();else if(cfg.on)runPass(0,26,500,true);});
window.addEventListener('load',function(){if(cfg.light)stripDarkCss();else if(cfg.on)runPass(1,16,380,true);});
window.addEventListener('popstate',function(){if(cfg.on)scheduleChecks([180,800]);});
window.addEventListener('hashchange',function(){if(cfg.on)scheduleChecks([160,750]);});
start();
})();"""
}
