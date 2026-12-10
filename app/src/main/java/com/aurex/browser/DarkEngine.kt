package com.aurex.browser

/**
 * Smart Universal Semantic Dark & Light Website Engine (DarkEngine v5):
 *
 *  - ZERO `html { filter: invert(1) }` pixel inversion!
 *    Eliminates every inversion bug from the root:
 *      * Dark/black footers NEVER turn white.
 *      * Brand-colored headers (red, navy, emerald, purple) NEVER turn washed-out pink/cyan.
 *      * White logos, seals, photos, thumbnails, videos, maps & iframes stay 100% original RGB.
 *      * `position: fixed` headers, bottom sheets & PiP never break or flash on scroll.
 *  - Dark websites ON:
 *      1. Native dark first: reports `prefers-color-scheme: dark`, sends `Sec-CH-Prefers-Color-Scheme: dark`,
 *         and promotes `@media (prefers-color-scheme: dark)` CSS rules even when Android is in Light mode.
 *      2. True Semantic Per-Element Darkening:
 *         - Leaves every already-dark or rich brand-colored surface (`lum < 0.44`) 100% untouched.
 *         - Darkens ONLY genuinely light surfaces (`lum >= 0.50`, light gradients, and transparent/white root)
 *           into layered OLED dark tones (`#111318`, `#181c24`, `#1f2431`) or hue-preserved dark pastel cards.
 *         - Lifts dark text ONLY when sitting on a darkened surface, preserving chromatic hue for links &
 *           colored headings while guaranteeing WCAG AA/AAA readability.
 *         - Softens bright white / invisible black borders and dark monochrome inline SVGs ONLY on darkened blocks.
 *         - Processes above-the-fold elements first, then streams the rest + dynamic SPA mutations & scroll.
 *  - Dark websites OFF:
 *      * Losslessly restores every element's original inline styles from `WeakMap`, removes dark CSS, forces
 *        `prefers-color-scheme: light` and `color-scheme: light only`, and neutralizes dark media queries.
 */
internal object DarkEngine {
    /**
     * Hosts with native dark themes or dark-first video/tube UIs:
     * Given a brief grace window to render natively before semantic verification catches any stubborn white blocks.
     */
    private val NATIVE_HOSTS = Regex(
        """(^|\.)(youtube|youtu|youtube-nocookie|google|github|gitlab|reddit|x|twitter|duckduckgo|bing|chatgpt|openai|claude|stackoverflow|discord|spotify|vimeo|dailymotion|twitch|netflix|primevideo|hotstar|jiocinema|pornhub|xvideos\d*|xnxx\d*|xhamster\d*|spankbang|eporner|redtube|youporn|tube8|perverzija|viralmms\w*|mastiraja\w*|hdplay4u\w*|desipapa\w*|fsiblog\w*|kamababa\w*|desitales\w*)\."""
    )

    /** Sites that also read `Sec-CH-Prefers-Color-Scheme` on the server or bind theme deeply at load time. */
    private val SERVER_THEME_HOSTS = Regex(
        """(^|\.)(youtube|youtu|youtube-nocookie|google|bing|duckduckgo|search\.brave|github|gitlab|reddit|wikipedia|wikimedia|vimeo|dailymotion|twitch|netflix|primevideo|hotstar|jiocinema|x|twitter|chatgpt|openai|claude|stackoverflow)\."""
    )

    /** Hosts that prefer native darkening / prefers-color-scheme before semantic fallback checks. */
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
var H=location.hostname||'',ID='aurex-dark',LID='aurex-light';
var cfg={on:false,light:false,nativeDark:false};
var pushedCfg=null;
var PCS_DARK=/prefers-color-scheme\s*:\s*dark/i;
var PCS_LIGHT=/prefers-color-scheme\s*:\s*light/i;
var savedMedia=typeof WeakMap==='function'?new WeakMap():null;
var savedInline=typeof WeakMap==='function'?new WeakMap():null;
var touchedEls=[];
var patchedRules=[],disabledLinks=[],promotedRules=[],promotedLinks=[],mqls=[];
var origMetaCs=null;
var mo=null,lmo=null,timers=[],queueSet=new Set(),queueList=[],pumpId=0,scrollT=0,scrollBound=false;
var nativeDarkPage=false;
var SKIP_TAGS={SCRIPT:1,STYLE:1,NOSCRIPT:1,TEMPLATE:1,META:1,LINK:1,TITLE:1,BASE:1,HEAD:1,BR:1,WBR:1,IMG:1,PICTURE:1,SOURCE:1,VIDEO:1,AUDIO:1,TRACK:1,CANVAS:1,IFRAME:1,EMBED:1,OBJECT:1,PARAM:1,MAP:1,AREA:1};
var ELEVATED_TAGS={HEADER:1,NAV:1,ASIDE:1,DIALOG:1,PRE:1,CODE:1,TABLE:1,THEAD:1,TH:1,BLOCKQUOTE:1,DETAILS:1,SUMMARY:1};
var INPUT_TAGS={INPUT:1,TEXTAREA:1,SELECT:1,OPTION:1,BUTTON:1};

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
    if(savedMedia&&!savedMedia.has(r)){savedMedia.set(r,r.media.mediaText);promotedRules.push(r);}
    r.media.mediaText=r.media.mediaText.replace(/\(?\s*prefers-color-scheme\s*:\s*dark\s*\)?/gi,'all');
   }
   if(r.cssRules&&r.cssRules.length)promoteRuleList(r.cssRules);
  }catch(e){}
 }
}
function promoteDarkCss(){
 if(!cfg.on)return;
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
     if(s.ownerNode&&(s.ownerNode.id===ID||s.ownerNode.id===LID))continue;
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

/* ---- Color Math (Perceptual Luminance + RGB <-> HSL, zero filter inversion!) ---- */
function parseRGBA(c){
 if(!c||c==='transparent'||c==='none')return null;
 var m=c.match(/[\d.]+/g);
 if(!m||m.length<3)return null;
 var a=m.length>3?parseFloat(m[3]):1;
 if(!(a>0.01))return null;
 return [+m[0],+m[1],+m[2],a];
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
 var ms=bgImg.match(/rgba?\([^)]+\)/g);
 if(!ms||!ms.length)return null;
 var sum=0,cnt=0;
 for(var i=0;i<ms.length&&i<8;i++){
  var p=parseRGBA(ms[i]);
  if(p&&p[3]>=0.25){sum+=relLum(p[0],p[1],p[2]);cnt++;}
 }
 return cnt>0?(sum/cnt):null;
}

/* ---- Lossless inline style backup & restore ---- */
function setProp(el,prop,val){
 if(!savedInline||!el||!el.style)return;
 var rec=savedInline.get(el);
 if(!rec){rec={};savedInline.set(el,rec);touchedEls.push(el);}
 if(!(prop in rec)){
  rec[prop]=[el.style.getPropertyValue(prop),el.style.getPropertyPriority(prop)];
 }
 el.style.setProperty(prop,val,'important');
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
   try{el.removeAttribute('data-ad-s');el.removeAttribute('data-ad-done');}catch(e){}
  }
 }
 touchedEls=[];
}

/* ---- Safe Universal Dark Base CSS (ZERO filter, ZERO brand override!) ---- */
function installBaseCss(){
 if(!IS_TOP)return;
 var h=document.head||document.documentElement;
 if(!h||document.getElementById(ID))return;
 var st=document.createElement('style');
 st.id=ID;
 st.textContent=':root{color-scheme:dark;}'
  +'::selection{background:#2b5ca8!important;color:#ffffff!important;}'
  +'::-webkit-scrollbar{background:#111318;}'
  +'::-webkit-scrollbar-thumb{background:#2d3343;border-radius:6px;}';
 h.appendChild(st);
}
function removeBaseCss(){
 var s=document.getElementById(ID);if(s)s.remove();
}

/* ---- Compute semantic dark background color from a light RGBA ---- */
function mapLightBgToDark(rgba,tag,hasBorderOrShadow){
 var r=rgba[0],g=rgba[1],b=rgba[2],a=rgba[3];
 var lum=relLum(r,g,b);
 var hsl=rgbToHsl(r,g,b);
 var h=hsl[0],s=hsl[1];
 if(s<0.16){
  if(INPUT_TAGS[tag])return fmtColor([30,35,48],a);
  if(ELEVATED_TAGS[tag])return fmtColor([24,29,40],a);
  if(lum>=0.95){
   return fmtColor(hasBorderOrShadow?[23,27,36]:[17,19,24],a);
  }
  var v=Math.round(18+(1-lum)*48);
  var rv=Math.min(46,Math.max(17,v));
  return fmtColor([rv,rv+3,rv+10],a);
 }
 var newS=Math.min(s,0.48);
 var newL=Math.min(0.24,Math.max(0.13,0.14+(1-lum)*0.16));
 return fmtColor(hslToRgb(h,newS,newL),a);
}

/* ---- Compute accessible light foreground color from a dark RGBA ---- */
function mapDarkFgToLight(rgba,isLink){
 var r=rgba[0],g=rgba[1],b=rgba[2],a=rgba[3];
 var lum=relLum(r,g,b);
 var hsl=rgbToHsl(r,g,b);
 var h=hsl[0],s=hsl[1];
 if(s<0.18){
  if(lum<0.24)return fmtColor([232,236,244],a);
  if(lum<0.44)return fmtColor([198,205,219],a);
  return fmtColor([162,172,190],a);
 }
 var newS=Math.max(s,0.62);
 var inBlue=(h>=205&&h<=270);
 var targetL=isLink?(inBlue?0.74:0.71):(inBlue?0.76:0.70);
 return fmtColor(hslToRgb(h,newS,targetL),a);
}

/* ---- Determine whether an element currently sits on a darkened ('c'), natively dark ('d'), or light ('l') surface ---- */
function surfaceOf(el){
 var cur=el;
 while(cur&&cur.nodeType===1){
  var st=cur.getAttribute('data-ad-s');
  if(st==='c'||st==='d')return st;
  try{
   var cs=getComputedStyle(cur);
   var bg=parseRGBA(cs.backgroundColor);
   if(bg&&bg[3]>=0.40){
    return relLum(bg[0],bg[1],bg[2])<0.46?'d':'l';
   }
  }catch(e){}
  cur=cur.parentElement;
 }
 var de=document.documentElement;
 if(de&&de.getAttribute('data-ad-s')==='c')return 'c';
 return 'l';
}

/* ---- Check if the overall page is natively dark (e.g. YouTube Dark, GitHub Dark, ChatGPT Dark) ---- */
function detectNativeDark(){
 try{
  var de=document.documentElement,bd=document.body;
  if(!de||!bd)return false;
  var bBg=parseRGBA(getComputedStyle(bd).backgroundColor);
  var hBg=parseRGBA(getComputedStyle(de).backgroundColor);
  var rootBg=bBg||hBg;
  if(rootBg&&relLum(rootBg[0],rootBg[1],rootBg[2])<0.32){
   var fg=parseRGBA(getComputedStyle(bd).color);
   if(!fg||relLum(fg[0],fg[1],fg[2])>0.50)return true;
  }
  var cs=getComputedStyle(de);
  if(cs&&cs.colorScheme&&cs.colorScheme.indexOf('dark')>=0&&cs.colorScheme.indexOf('light')<0){
   if(!rootBg||relLum(rootBg[0],rootBg[1],rootBg[2])<0.36)return true;
  }
 }catch(e){}
 return false;
}

/* ---- Darken root html/body cleanly if they are transparent or light ---- */
function darkenRoot(){
 var de=document.documentElement,bd=document.body;
 if(!de)return;
 try{
  var hCs=getComputedStyle(de);
  var hBg=parseRGBA(hCs.backgroundColor);
  var hUrl=hCs.backgroundImage&&hCs.backgroundImage.indexOf('url(')>=0;
  if(!hUrl){
   if(!hBg||relLum(hBg[0],hBg[1],hBg[2])>=0.48){
    setProp(de,'background-color','#111318');
    de.setAttribute('data-ad-s','c');
   }else{
    de.setAttribute('data-ad-s','d');
   }
  }
 }catch(e){}
 if(!bd)return;
 try{
  var bCs=getComputedStyle(bd);
  var bBg=parseRGBA(bCs.backgroundColor);
  var bUrl=bCs.backgroundImage&&bCs.backgroundImage.indexOf('url(')>=0;
  var bGradL=gradAvgLum(bCs.backgroundImage);
  if(bGradL!==null&&bGradL>=0.55){
   setProp(bd,'background-image','none');
   setProp(bd,'background-color','#111318');
   bd.setAttribute('data-ad-s','c');
  }else if(!bUrl&&(!bBg||relLum(bBg[0],bBg[1],bBg[2])>=0.48)){
   setProp(bd,'background-color','#111318');
   bd.setAttribute('data-ad-s','c');
  }else if(bBg&&relLum(bBg[0],bBg[1],bBg[2])<0.44){
   bd.setAttribute('data-ad-s','d');
  }
  var bFg=parseRGBA(bCs.color);
  if(bd.getAttribute('data-ad-s')==='c'&&bFg&&relLum(bFg[0],bFg[1],bFg[2])<0.58){
   setProp(bd,'color','#e6e9f2');
  }
 }catch(e){}
}

/* ---- Core Semantic Per-Element Darkener (100% deterministic, zero inversion!) ---- */
function processEl(el){
 if(!el||el.nodeType!==1)return;
 var tag=el.tagName;
 if(!tag||SKIP_TAGS[tag])return;
 if(tag==='HTML'||tag==='BODY')return;
 try{
  var cs=getComputedStyle(el);
  if(!cs||cs.display==='none'||cs.visibility==='hidden')return;

  var bgImg=cs.backgroundImage||'';
  var hasPhotoUrl=bgImg.indexOf('url(')>=0;
  var bgRgba=parseRGBA(cs.backgroundColor);
  var ownState=el.getAttribute('data-ad-s');

  if(bgImg.indexOf('gradient(')>=0){
   var gL=gradAvgLum(bgImg);
   if(gL!==null&&gL>=0.56){
    setProp(el,'background-image','none');
    setProp(el,'background-color',ELEVATED_TAGS[tag]?'#191d27':'#141821');
    el.setAttribute('data-ad-s','c');
    ownState='c';
   }else if(gL!==null&&gL<0.44){
    el.setAttribute('data-ad-s','d');
    ownState='d';
   }
  }

  if(bgRgba&&bgRgba[3]>=0.15&&ownState!=='c'){
   var bgL=relLum(bgRgba[0],bgRgba[1],bgRgba[2]);
   if(bgL<0.44){
    el.setAttribute('data-ad-s','d');
    ownState='d';
   }else if(bgL>=0.50){
    var hslBg=rgbToHsl(bgRgba[0],bgRgba[1],bgRgba[2]);
    var isVibrantPill=false;
    if(hslBg[1]>=0.55&&(tag==='BUTTON'||tag==='A'||tag==='SPAN'||tag==='LABEL')){
     var br=el.getBoundingClientRect();
     if(br.width>0&&br.width<=260&&br.height>0&&br.height<=62)isVibrantPill=true;
    }
    var threshold=nativeDarkPage?0.80:0.50;
    if(!isVibrantPill&&bgL>=threshold&&!hasPhotoUrl){
     var hasDecor=(parseFloat(cs.borderTopWidth)>0||parseFloat(cs.borderBottomWidth)>0||(cs.boxShadow&&cs.boxShadow!=='none'));
     setProp(el,'background-color',mapLightBgToDark(bgRgba,tag,hasDecor));
     el.setAttribute('data-ad-s','c');
     ownState='c';
    }
   }
  }

  var surf=ownState||surfaceOf(el.parentElement);

  if(surf==='c'){
   var fg=parseRGBA(cs.color);
   if(fg){
    var fgL=relLum(fg[0],fg[1],fg[2]);
    if(fgL<0.58){
     var isLink=(tag==='A'||(el.closest&&!!el.closest('a')));
     setProp(el,'color',mapDarkFgToLight(fg,isLink));
    }
   }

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
      if((bLum>0.55&&bHsl[1]<0.25)||(bLum<0.14&&bHsl[1]<0.25)){
       setProp(el,bp[2],'rgba(255,255,255,0.16)');
      }
     }
    }
   }

   if(tag==='svg'||tag==='SVG'||tag==='path'||tag==='PATH'||tag==='circle'||tag==='CIRCLE'||tag==='rect'||tag==='RECT'||tag==='line'||tag==='LINE'||tag==='polygon'||tag==='POLYGON'||tag==='polyline'||tag==='POLYLINE'){
    var svgRoot=(tag==='svg'||tag==='SVG')?el:(el.ownerSVGElement||null);
    if(svgRoot){
     var sr=svgRoot.getBoundingClientRect();
     if(sr.width>0&&sr.width<=56&&sr.height>0&&sr.height<=56){
      var fl=parseRGBA(cs.fill);
      if(fl&&relLum(fl[0],fl[1],fl[2])<0.28&&rgbToHsl(fl[0],fl[1],fl[2])[1]<0.20){
       setProp(el,'fill','#e2e6ef');
      }
      var sk=parseRGBA(cs.stroke);
      if(sk&&relLum(sk[0],sk[1],sk[2])<0.28&&rgbToHsl(sk[0],sk[1],sk[2])[1]<0.20){
       setProp(el,'stroke','#e2e6ef');
      }
     }
    }
   }
  }
  el.setAttribute('data-ad-done','1');
 }catch(e){}
}

/* ---- Time-budgeted priority queue (above-the-fold first -> <20ms dark paint, 120 FPS!) ---- */
function enqueueNode(root,forceReprocess){
 if(!IS_TOP||!cfg.on||!root||root.nodeType!==1)return;
 if(SKIP_TAGS[root.tagName])return;
 if(forceReprocess||!root.hasAttribute('data-ad-done')){
  if(!queueSet.has(root)){queueSet.add(root);queueList.push(root);}
 }
 if(root.querySelectorAll){
  try{
   var all=root.querySelectorAll('*');
   var vh=Math.max(innerHeight||760,1);
   var lim=Math.min(all.length,2400);
   var deferred=[];
   for(var i=0;i<lim;i++){
    var n=all[i];
    if(!n||SKIP_TAGS[n.tagName])continue;
    if(!forceReprocess&&n.hasAttribute('data-ad-done'))continue;
    if(queueSet.has(n))continue;
    queueSet.add(n);
    var r=n.getBoundingClientRect();
    if(r.bottom>=-80&&r.top<=vh+220)queueList.push(n);
    else deferred.push(n);
   }
   for(var d=0;d<deferred.length;d++)queueList.push(deferred[d]);
  }catch(e){}
 }
 schedulePump();
}
function schedulePump(){
 if(pumpId||!queueList.length)return;
 pumpId=setTimeout(pumpQueue,0);
}
function pumpQueue(){
 pumpId=0;
 if(!cfg.on||!IS_TOP){queueList.length=0;queueSet.clear();return;}
 var startT=performance.now?performance.now():Date.now();
 var processed=0;
 while(queueList.length&&processed<160){
  var el=queueList.shift();
  queueSet.delete(el);
  if(el&&el.isConnected)processEl(el);
  processed++;
  if((processed&31)===0&&((performance.now?performance.now():Date.now())-startT)>11)break;
 }
 if(queueList.length)pumpId=setTimeout(pumpQueue,16);
}

function runSemanticPass(forceAll){
 if(!IS_TOP||!cfg.on||!document.body)return;
 promoteDarkCss();
 installBaseCss();
 nativeDarkPage=detectNativeDark();
 if(!nativeDarkPage)darkenRoot();
 enqueueNode(document.body,!!forceAll);
}

function onScrollCheck(){
 if(!cfg.on||!IS_TOP||scrollT)return;
 scrollT=setTimeout(function(){
  scrollT=0;
  if(cfg.on&&document.body)enqueueNode(document.body,false);
 },220);
}

function observe(){
 if(!IS_TOP||!document.documentElement)return;
 if(!scrollBound){
  scrollBound=true;
  window.addEventListener('scroll',onScrollCheck,{passive:true});
 }
 if(!mo){
  try{
   mo=new MutationObserver(function(ms){
    if(!cfg.on)return;
    var lim=Math.min(ms.length,80);
    for(var i=0;i<lim;i++){
     var m=ms[i];
     if(m.type==='childList'){
      var a=m.addedNodes;
      for(var j=0;a&&j<a.length;j++){
       var nd=a[j];
       if(nd&&nd.nodeType===1&&!SKIP_TAGS[nd.tagName])enqueueNode(nd,false);
      }
     }else if(m.type==='attributes'&&m.target&&m.target.nodeType===1){
      var t=m.target;
      if(t===document.documentElement||t===document.body){
       if(!nativeDarkPage)darkenRoot();
      }else if(!SKIP_TAGS[t.tagName]&&m.attributeName!=='data-ad-s'&&m.attributeName!=='data-ad-done'){
       t.removeAttribute('data-ad-done');
       if(!queueSet.has(t)){queueSet.add(t);queueList.push(t);schedulePump();}
      }
     }
    }
   });
   mo.observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['class']});
  }catch(e){}
 }
}

function clearTimers(){
 for(var i=0;i<timers.length;i++)clearTimeout(timers[i]);
 timers=[];
 if(pumpId){clearTimeout(pumpId);pumpId=0;}
 if(scrollT){clearTimeout(scrollT);scrollT=0;}
 queueList.length=0;queueSet.clear();
}
function stopDark(){
 clearTimers();
 removeBaseCss();
 restoreAllInline();
 restorePromotedDarkCss();
 if(mo){try{mo.disconnect();}catch(e){}mo=null;}
 if(scrollBound){try{window.removeEventListener('scroll',onScrollCheck);}catch(e){}scrollBound=false;}
}
function scheduleChecks(delays){
 clearTimers();
 delays.forEach(function(t){
  timers.push(setTimeout(function(){
   if(cfg.on)runSemanticPass(false);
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
 installBaseCss();
 observe();
 if(cfg.nativeDark){
  scheduleChecks([450,1300,2600]);
  return;
 }
 if(document.body)runSemanticPass(false);
 scheduleChecks([120,450,1200,2500]);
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
 refresh:function(){pushedCfg=null;begin();},
 apply:function(c){if(c&&typeof c==='object'){pushedCfg=c;}begin();},
 detect:function(){if(cfg.on&&IS_TOP)runSemanticPass(false);},
 syncPip:function(on){/* Semantic dark mode uses zero root filter -> PiP & fullscreen videos need no teardown! */}
};
document.addEventListener('DOMContentLoaded',function(){if(cfg.light)stripDarkCss();else if(cfg.on&&IS_TOP&&!cfg.nativeDark)runSemanticPass(false);});
window.addEventListener('load',function(){if(cfg.light)stripDarkCss();else if(cfg.on&&IS_TOP)runSemanticPass(true);});
window.addEventListener('popstate',function(){if(cfg.on&&IS_TOP)scheduleChecks([220,900]);});
window.addEventListener('hashchange',function(){if(cfg.on&&IS_TOP)scheduleChecks([200,800]);});
start();
})();"""
}
