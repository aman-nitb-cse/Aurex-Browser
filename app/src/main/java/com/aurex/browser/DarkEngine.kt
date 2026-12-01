package com.aurex.browser

/**
 * Smart Bidirectional Dark & Light Website Engine, independent of the Android system theme.
 *
 *  - Dark websites ON:
 *      1. Native dark first: reports `prefers-color-scheme: dark`, sends `Sec-CH-Prefers-Color-Scheme: dark`,
 *         and lets modern dark-capable websites render their true native dark theme with zero CSS filter.
 *      2. Smart OLED fallback: if a website renders a genuinely light page (checked across 9 viewport points,
 *         body/html background, dark-mode attributes, and foreground text contrast), applies a crisp neutral
 *         OLED dark filter (`invert(0.94) hue-rotate(180deg) contrast(104%)` on `#ffffff` root) while
 *         counter-inverting photos, thumbnails, videos, canvas, and embeds cleanly.
 *      3. Cross-origin iframes never run the invert filter independently (prevents double-inverted players).
 *  - Dark websites OFF (Light theme, Dark websites = Off, or per-site off):
 *      * Removes dark filter immediately, forces `prefers-color-scheme: light` & `color-scheme: light only`,
 *        and neutralizes `@media (prefers-color-scheme: dark)` stylesheet rules cleanly.
 */
internal object DarkEngine {
    /**
     * Hosts with native dark themes or dark-first video UIs:
     * WebView's native dark / `prefers-color-scheme: dark` is used directly, never the CSS invert filter.
     */
    private val NATIVE_HOSTS = Regex(
        """(^|\.)(youtube|youtu|youtube-nocookie|google|github|gitlab|reddit|x|twitter|duckduckgo|bing|chatgpt|openai|claude|stackoverflow|discord|spotify|vimeo|dailymotion|twitch|netflix|primevideo|hotstar|jiocinema|pornhub|xvideos\d*|xnxx\d*|xhamster\d*|spankbang|eporner|redtube|youporn|tube8|perverzija)\."""
    )

    /** Sites that also read `Sec-CH-Prefers-Color-Scheme` on the server or bind theme deeply at load time. */
    private val SERVER_THEME_HOSTS = Regex(
        """(^|\.)(youtube|youtu|youtube-nocookie|google|bing|duckduckgo|search\.brave|github|gitlab|reddit|wikipedia|wikimedia|vimeo|dailymotion|twitch|netflix|primevideo|hotstar|jiocinema|x|twitter|chatgpt|openai|claude|stackoverflow)\."""
    )

    /** Hosts that use native darkening / prefers-color-scheme instead of the CSS invert filter. */
    fun isNativeHost(host: String?): Boolean = !host.isNullOrBlank() && NATIVE_HOSTS.containsMatchIn(host.lowercase())

    /** Hosts that benefit from a clean no-cache reload with `Sec-CH-Prefers-Color-Scheme` on dark<->light flip. */
    fun needsReloadOnFlip(host: String?): Boolean = !host.isNullOrBlank() && SERVER_THEME_HOSTS.containsMatchIn(host.lowercase())

    fun hostKey(host: String?): String = host.orEmpty().lowercase().removePrefix("www.")

    const val REFRESH_JS = "window.__aurexDark&&window.__aurexDark.refresh();"

    /** Idempotent: safe to run as document-start script AND again from onPageFinished. */
    val JS = """(function(){
if(window.__aurexDark)return;
if(!/^https?:${'$'}/.test(location.protocol))return;
var API=window.AurexDark;if(!API)return;
var IS_TOP=(window===window.top);
var H=location.hostname||'',ID='aurex-dark',LID='aurex-light',NID='aurex-dark-native';
var cfg={on:false,light:false,nativeDark:false};
var tm=0,mo=null,lmo=null,pend=new Map(),timers=[];
var INV='invert(0.94) hue-rotate(180deg)';
var COUNTER='invert(1) hue-rotate(180deg)';
var PCS_DARK=/prefers-color-scheme\s*:\s*dark/i;
var PCS_LIGHT=/prefers-color-scheme\s*:\s*light/i;
var savedMedia=typeof WeakMap==='function'?new WeakMap():null;
var patchedRules=[],disabledLinks=[],mqls=[];
var origMetaCs=null;

function readCfg(){
 try{cfg=JSON.parse(API.cfg(H));}catch(e){cfg={on:false,light:false,nativeDark:false};}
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

/* ---- Force Light Mode (neutralizes system-dark prefers-color-scheme: dark!) ---- */
function patchRuleList(rules){
 if(!rules)return;
 for(var i=0;i<rules.length;i++){
  var r=rules[i];
  if(!r)continue;
  try{
   if(r.media&&r.media.mediaText&&PCS_DARK.test(r.media.mediaText)){
    if(savedMedia&&!savedMedia.has(r)){
     savedMedia.set(r,r.media.mediaText);
     patchedRules.push(r);
    }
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
   try{
    var r=patchedRules[k],orig=savedMedia.get(r);
    if(orig&&r.media)r.media.mediaText=orig;
   }catch(e){}
  }
  patchedRules=[];
 }
 for(var d=0;d<disabledLinks.length;d++){
  try{disabledLinks[d].disabled=false;disabledLinks[d].removeAttribute('data-al-dis');}catch(e){}
 }
 disabledLinks=[];
}

/* ---- Native Dark Hint (enables sites with built-in dark themes cleanly) ---- */
function applyNativeHint(){
 var h=document.head||document.documentElement;
 if(h&&!document.getElementById(NID)){
  var st=document.createElement('style');
  st.id=NID;
  st.textContent=':root{color-scheme:dark light;}';
  h.appendChild(st);
 }
 try{
  var html=document.documentElement;
  if(html&&H.indexOf('wikipedia')>=0&&html.classList){
   html.classList.remove('skin-theme-clientpref-day');
   html.classList.add('skin-theme-clientpref-night');
  }
 }catch(e){}
}
function clearNativeHint(){var s=document.getElementById(NID);if(s)s.remove();}

/* ---- Smart True-OLED Dark Filter (top frame ONLY, never inside iframes!) ---- */
function css(){
 return 'html{background-color:#ffffff!important;min-height:100%!important;filter:'+INV+' contrast(104%)!important;color-scheme:light!important;}'
 +'img:not([data-ad-k]),picture,video,canvas,iframe,embed,object,[data-ad-bg]{filter:'+COUNTER+'!important;}'
 +'picture img,picture source,[data-ad-bg] img,[data-ad-bg] picture,[data-ad-bg] video,[data-ad-bg] canvas,[data-ad-bg] iframe,[data-ad-bg] [data-ad-bg]{filter:none!important;}'
 +'svg image{filter:'+COUNTER+'!important;}'
 +':fullscreen,:-webkit-full-screen{filter:'+COUNTER+'!important;background:#000!important;}'
 +':fullscreen video,:fullscreen img,:fullscreen canvas,:fullscreen iframe,:-webkit-full-screen video,:-webkit-full-screen img{filter:none!important;}';
}
function install(){
 if(!IS_TOP||window.__lqPipOn)return;
 if(document.getElementById(ID))return;
 clearNativeHint();
 var st=document.createElement('style');st.id=ID;st.textContent=css();
 (document.head||document.documentElement).appendChild(st);
}
function uninstall(){var s=document.getElementById(ID);if(s)s.remove();}
function parseLum(c){
 var m=c&&c.match(/[\d.]+/g);if(!m||m.length<3)return null;
 var a=m.length>3?parseFloat(m[3]):1;if(a<0.45)return null;
 return (0.2126*m[0]+0.7152*m[1]+0.0722*m[2])/255;
}
function effBg(el){
 while(el&&el.nodeType===1){
  var l=parseLum(getComputedStyle(el).backgroundColor);
  if(l!==null)return l;
  el=el.parentElement;
 }
 return 1;
}
function hasExplicitDarkAttr(){
 try{
  var de=document.documentElement,bd=document.body;
  var els=[de,bd];
  for(var i=0;i<els.length;i++){
   var e=els[i];if(!e)continue;
   if(e.hasAttribute('dark'))return true;
   var dt=(e.getAttribute('data-theme')||e.getAttribute('data-color-mode')||e.getAttribute('data-bs-theme')||e.getAttribute('theme')||'').toLowerCase();
   if(dt==='dark'||dt==='night'||dt==='black'||dt==='amoled')return true;
   var cls=' '+(e.className&&typeof e.className==='string'?e.className:'').toLowerCase()+' ';
   if(/\s(dark|dark-mode|dark-theme|theme-dark|night-mode|skin-theme-clientpref-night)\s/.test(cls))return true;
  }
 }catch(e){}
 return false;
}
function pageIsDark(){
 try{
  var body=document.body,de=document.documentElement;
  if(!body||!de)return false;
  var hadFilter=!!document.getElementById(ID);
  if(hadFilter)uninstall();
  var fgLum=parseLum(getComputedStyle(body).color);
  var bodyBg=parseLum(getComputedStyle(body).backgroundColor);
  var htmlBg=parseLum(getComputedStyle(de).backgroundColor);
  var rootBg=(bodyBg!==null)?bodyBg:((htmlBg!==null)?htmlBg:1);
  var vw=Math.max(innerWidth||360,1),vh=Math.max(innerHeight||640,1);
  var pts=[[.5,.15],[.2,.35],[.5,.35],[.8,.35],[.2,.6],[.5,.6],[.8,.6],[.5,.82]];
  var n=0,d=0;
  for(var i=0;i<pts.length;i++){
   var el=document.elementFromPoint(vw*pts[i][0],vh*pts[i][1]);
   if(el){n++;if(effBg(el)<0.42)d++;}
  }
  var isDark=false;
  if(rootBg<0.42&&(!n||d>=Math.ceil(n*0.45)))isDark=true;
  else if(n>0&&d>=Math.ceil(n*0.55))isDark=true;
  else if(hasExplicitDarkAttr()&&(rootBg<0.52||(fgLum!==null&&fgLum>0.62)))isDark=true;
  else if(fgLum!==null&&fgLum>0.68&&rootBg<0.55)isDark=true;
  if(hadFilter&&!isDark)install();
  return isDark;
 }catch(e){return false;}
}
function detect(){
 if(!IS_TOP||!cfg.on||!document.body)return;
 if(window.__lqPipOn){uninstall();return;}
 if(pageIsDark()){uninstall();applyNativeHint();}
 else{install();}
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
function markBg(el){
 var tn=el.tagName;
 if(!tn||tn==='HTML'||tn==='BODY'||tn==='IMG'||tn==='PICTURE'||tn==='VIDEO'||tn==='CANVAS'||tn==='IFRAME'||tn==='SCRIPT'||tn==='STYLE'||tn==='svg'||tn==='SVG')return;
 if(el.hasAttribute('data-ad-bg'))return;
 var b=getComputedStyle(el).backgroundImage;
 if(!b||b==='none'||b.indexOf('url(')<0)return;
 if(SVG_RE.test(b))return;
 var r=el.getBoundingClientRect();
 if(r.width<24||r.height<24)return;
 if(r.width>=innerWidth*0.92&&r.height>=innerHeight*0.65&&el.children.length>6)return;
 el.setAttribute('data-ad-bg','');
}
function mark(el){if(el.nodeType!==1)return;if(el.tagName==='IMG')markImg(el);else markBg(el);}
function queue(n,deep){if(!IS_TOP||!n||n.nodeType!==1)return;pend.set(n,deep||pend.get(n)||false);if(!tm)tm=setTimeout(flush,90);}
function flush(){
 tm=0;var c=0,it=pend.entries(),x;
 if(document.hidden||!document.getElementById(ID)){pend.clear();return;}
 while(c<140&&!(x=it.next()).done){
  var n=x.value[0],deep=x.value[1];pend.delete(n);c++;
  if(!n.isConnected)continue;
  try{mark(n);if(deep&&n.querySelectorAll){var d=n.querySelectorAll('*'),lim=Math.min(d.length,200),i;for(i=0;i<lim;i++)mark(d[i]);for(i=lim;i<d.length;i++)pend.set(d[i],false);}}catch(e){}
 }
 if(pend.size)tm=setTimeout(flush,90);
}
function observe(){
 if(!IS_TOP||mo||!document.documentElement)return;
 try{
  mo=new MutationObserver(function(ms){
   if(!document.getElementById(ID))return;
   for(var i=0;i<ms.length;i++){var m=ms[i];
    if(m.type==='childList'){for(var j=0;j<m.addedNodes.length;j++)queue(m.addedNodes[j],true);}
    else queue(m.target,false);}
  });
  mo.observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['style']});
 }catch(e){}
}
document.addEventListener('load',function(e){var t=e.target;if(t&&t.tagName==='IMG'&&cfg.on&&IS_TOP&&document.getElementById(ID))markImg(t);},true);
function clearTimers(){for(var i=0;i<timers.length;i++)clearTimeout(timers[i]);timers=[];}
function stopDark(){clearTimers();uninstall();clearNativeHint();if(mo){try{mo.disconnect();}catch(e){}mo=null;}pend.clear();}
function begin(){
 readCfg();
 notifyMqls();
 if(cfg.light){
  stopDark();
  applyLight();
  clearTimers();
  [250,900,2200].forEach(function(t){timers.push(setTimeout(stripDarkCss,t));});
  return;
 }
 clearLight();
 if(cfg.nativeDark){
  stopDark();
  applyNativeHint();
  return;
 }
 if(!cfg.on||!IS_TOP){stopDark();return;}
 applyNativeHint();
 observe();
 clearTimers();
 if(document.body){detect();queue(document.documentElement,true);}
 [180,650,1600,3200].forEach(function(t){timers.push(setTimeout(function(){detect();if(document.getElementById(ID))queue(document.documentElement,true);},t));});
}
function start(){
 readCfg();
 if(!document.documentElement){
  var o=new MutationObserver(function(){if(document.documentElement){o.disconnect();begin();}});
  o.observe(document,{childList:true});return;
 }
 begin();
}
window.__aurexDark={refresh:function(){begin();if(cfg.on)detect();}};
document.addEventListener('DOMContentLoaded',function(){if(cfg.light)stripDarkCss();else if(cfg.on&&IS_TOP){detect();if(document.getElementById(ID))queue(document.documentElement,true);}});
window.addEventListener('load',function(){if(cfg.light)stripDarkCss();else if(cfg.on&&IS_TOP){detect();if(document.getElementById(ID))queue(document.documentElement,true);}});
start();
})();"""
}
