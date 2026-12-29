package com.aurex.browser

import android.content.Context
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Synchronous 0ms-flash CSS cache + document-start bootstrap script for
 * Safari-style "Hide Distracting Items".
 *
 * - Normal tabs: mirrored to SharedPreferences (`aurex_distractions_css_v1`) so
 *   even cold-start WebViews get 0ms CSS at document-start before Dart finishes init.
 * - Private tabs: RAM-only (`privateCss`), cleared when Private tabs close.
 */
object AurexDistractionCache {
    private const val PREFS_NAME = "aurex_distractions_css_v1"
    private const val KEY_MAP = "css_map_json"

    private val normalCss = ConcurrentHashMap<String, String>()
    private val privateCss = ConcurrentHashMap<String, String>()
    @Volatile private var loadedFromDisk = false

    fun hostKey(rawHost: String?): String {
        val h = rawHost.orEmpty().trim().lowercase()
        if (h.isEmpty()) return ""
        return h.removePrefix("www.")
    }

    fun ensureLoaded(ctx: Context) {
        if (loadedFromDisk) return
        synchronized(this) {
            if (loadedFromDisk) return
            loadedFromDisk = true
            runCatching {
                val raw = ctx.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getString(KEY_MAP, null) ?: return@runCatching
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = hostKey(keys.next())
                    val v = obj.optString(k, "")
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        normalCss[k] = v
                    }
                }
            }
        }
    }

    fun cssFor(ctx: Context, rawHost: String?, incognito: Boolean): String {
        if (!incognito) ensureLoaded(ctx)
        val key = hostKey(rawHost)
        if (key.isEmpty()) return ""
        return (if (incognito) privateCss else normalCss)[key].orEmpty()
    }

    fun setHostCss(ctx: Context, rawHost: String?, incognito: Boolean, css: String) {
        if (!incognito) ensureLoaded(ctx)
        val key = hostKey(rawHost)
        if (key.isEmpty()) return
        val map = if (incognito) privateCss else normalCss
        if (css.isBlank()) map.remove(key) else map[key] = css
        if (!incognito) persistNormal(ctx)
    }

    fun replaceAllNormal(ctx: Context, entries: Map<String, String>) {
        loadedFromDisk = true
        normalCss.clear()
        entries.forEach { (rawK, v) ->
            val k = hostKey(rawK)
            if (k.isNotEmpty() && v.isNotBlank()) {
                normalCss[k] = v
            }
        }
        persistNormal(ctx)
    }

    fun clear(ctx: Context, incognitoOnly: Boolean) {
        privateCss.clear()
        if (!incognitoOnly) {
            loadedFromDisk = true
            normalCss.clear()
            runCatching {
                ctx.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_MAP)
                    .apply()
            }
        }
    }

    private fun persistNormal(ctx: Context) {
        runCatching {
            val obj = JSONObject()
            normalCss.forEach { (k, v) ->
                if (k.isNotEmpty() && v.isNotBlank()) obj.put(k, v)
            }
            ctx.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MAP, obj.toString())
                .apply()
        }
    }

    /**
     * Runs at document-start in every top frame: ~0.05ms on clean sites,
     * 0ms flash on sites with hidden items. 100% Trusted Types CSP compliant.
     */
    val BOOT_JS = """(function(){try{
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
}catch(e){}})();"""
}
