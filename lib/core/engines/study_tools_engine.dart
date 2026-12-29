/// Pure-Dart Study Tools Engine matching Kotlin `StudyTools.kt`:
///  - `ReaderEngine`: Distraction-free Reader Mode (progress bar, read-time, OLED/Dark/Sepia/Light,
///    Serif/Sans/Mono, A-/A+ font size, Tight/Normal/Wide line spacing, saved prefs) + clean TTS text extractor.
///  - `BookmarkValidator`: Safe http/https URL normalizer for custom bookmarks.
class ReaderEngine {
  static const String _templateJs = r'''(function(){
try{
if(document.getElementById('__axReaderRoot')){
 window.location.reload();
 return 'exit';
}
var titleEl=document.querySelector('article h1, main h1, h1');
var pageTitle=(titleEl&&titleEl.innerText?titleEl.innerText.trim():'')||document.title||'Article';
var root=document.querySelector('article')||document.querySelector('main,[role="main"]');
if(!root){
 var best=document.body,maxScore=0;
 document.querySelectorAll('div,section').forEach(function(el){
  var pCount=el.querySelectorAll('p').length;
  var len=el.innerText?el.innerText.trim().length:0;
  var score=len+pCount*120;
  if(len>260&&len<80000&&score>maxScore){maxScore=score;best=el;}
 });
 root=best;
}
if(!root)return 'none';
var clone=root.cloneNode(true);
clone.querySelectorAll('script,style,noscript,nav,header,footer,aside,form,iframe,button,select,input,svg,[role="navigation"],[role="banner"],[role="complementary"],[class*="share"],[class*="social"],[class*="comment"],[class*="related"],[class*="newsletter"],[class*="cookie"],[class*="advert"],[class*="promo"],[class*="sidebar"]').forEach(function(e){e.remove();});
var plain=(clone.innerText||'').replace(/\s+/g,' ').trim();
if(plain.length<80)return 'none';
var words=plain.split(' ').filter(function(w){return w.length>0;}).length;
var mins=Math.max(1,Math.round(words/210));

var PREF_KEY='__axReaderPrefs';
var pref={theme:'oled',font:'serif',size:19,lh:1.75};
try{var sv=JSON.parse(localStorage.getItem(PREF_KEY)||'{}');if(sv.theme)pref.theme=sv.theme;if(sv.font)pref.font=sv.font;if(sv.size)pref.size=Math.max(14,Math.min(28,sv.size|0));if(sv.lh)pref.lh=Math.max(1.35,Math.min(2.2,Number(sv.lh)||1.75));}catch(e){}
function savePref(){try{localStorage.setItem(PREF_KEY,JSON.stringify(pref));}catch(e){}}

var THEMES={
 oled:{bg:'#000000',fg:'#f2f2f7',sub:'#98989f',card:'#141418',code:'#1c1c20',bdr:'rgba(255,255,255,0.14)'},
 dark:{bg:'#12141a',fg:'#eceef5',sub:'#9aa0b0',card:'#1b1f29',code:'#202532',bdr:'rgba(255,255,255,0.12)'},
 sepia:{bg:'#f5eedc',fg:'#3a2e22',sub:'#7a6754',card:'#ebe1ca',code:'#e6dac0',bdr:'rgba(58,46,34,0.16)'},
 light:{bg:'#ffffff',fg:'#1a1c20',sub:'#636874',card:'#f2f4f8',code:'#eef1f6',bdr:'rgba(0,0,0,0.12)'}
};
var FONTS={
 serif:'Georgia, "Times New Roman", serif',
 sans:'-apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif',
 mono:'ui-monospace, SFMono-Regular, Menlo, Consolas, monospace'
};

document.head&&document.head.querySelectorAll('style[id="aurex-dark"],style[id="aurex-light"]').forEach(function(e){e.remove();});
document.body.innerHTML='';
var st=document.createElement('style');
st.id='__axReaderStyle';
(document.head||document.documentElement).appendChild(st);

var bar=document.createElement('div');
bar.id='__axReaderProg';
bar.innerHTML='<div id="__axReaderProgFill"></div>';
document.body.appendChild(bar);

var wrap=document.createElement('div');
wrap.id='__axReaderRoot';
var hdr=document.createElement('div');
hdr.id='__axReaderHdr';
hdr.innerHTML='<h1 id="__axReaderTitle"></h1><div id="__axReaderMeta"></div>';
hdr.querySelector('#__axReaderTitle').textContent=pageTitle;
hdr.querySelector('#__axReaderMeta').textContent=mins+' min read \u00B7 '+words.toLocaleString()+' words \u00B7 '+location.hostname.replace(/^www\./,'');
wrap.appendChild(hdr);
wrap.appendChild(clone);
document.body.appendChild(wrap);

var fab=document.createElement('div');
fab.id='__axReaderFab';
fab.innerHTML='<button id="__axRbAa" type="button">Aa</button><button id="__axRbX" type="button">\u2715</button>';
document.body.appendChild(fab);

var sheet=document.createElement('div');
sheet.id='__axReaderSheet';
sheet.style.display='none';
sheet.innerHTML=
 '<div class="__axRow"><span class="__axLbl">Theme</span><div class="__axPills">'
 +'<button data-th="oled">OLED</button><button data-th="dark">Dark</button><button data-th="sepia">Sepia</button><button data-th="light">Light</button></div></div>'
 +'<div class="__axRow"><span class="__axLbl">Font</span><div class="__axPills">'
 +'<button data-fn="serif">Serif</button><button data-fn="sans">Sans</button><button data-fn="mono">Mono</button></div></div>'
 +'<div class="__axRow"><span class="__axLbl">Size</span><div class="__axPills">'
 +'<button id="__axSzDec">A\u2212</button><span id="__axSzVal"></span><button id="__axSzInc">A+</button></div></div>'
 +'<div class="__axRow"><span class="__axLbl">Spacing</span><div class="__axPills">'
 +'<button data-lh="1.45">Tight</button><button data-lh="1.75">Normal</button><button data-lh="2.05">Wide</button></div></div>';
document.body.appendChild(sheet);

function applyStyle(){
 var t=THEMES[pref.theme]||THEMES.oled;
 var f=FONTS[pref.font]||FONTS.serif;
 var ac='__AUREX_ACCENT_HEX__';
 st.textContent=
  '*{box-sizing:border-box!important;filter:none!important;}'
  +'html,body{background:'+t.bg+'!important;color:'+t.fg+'!important;margin:0!important;padding:0!important;}'
  +'#__axReaderProg{position:fixed;top:0;left:0;right:0;height:3px;background:'+t.bdr+';z-index:2147483640;}'
  +'#__axReaderProgFill{height:100%;width:0%;background:'+ac+';transition:width 80ms linear;}'
  +'#__axReaderRoot{max-width:720px!important;margin:0 auto!important;padding:24px 20px 110px!important;font:'+pref.size+'px/'+pref.lh+' '+f+'!important;color:'+t.fg+'!important;}'
  +'#__axReaderHdr{margin-bottom:22px;padding-bottom:16px;border-bottom:1px solid '+t.bdr+';}'
  +'#__axReaderTitle{margin:0 0 8px!important;font-size:1.55em!important;line-height:1.22!important;letter-spacing:-0.4px!important;color:'+t.fg+'!important;}'
  +'#__axReaderMeta{font:500 13px/1.4 -apple-system,Roboto,sans-serif!important;color:'+t.sub+'!important;}'
  +'#__axReaderRoot h1,#__axReaderRoot h2,#__axReaderRoot h3{color:'+t.fg+'!important;line-height:1.28!important;margin:1.3em 0 0.5em!important;}'
  +'#__axReaderRoot p{margin:0 0 1.05em!important;color:'+t.fg+'!important;}'
  +'#__axReaderRoot a{color:'+ac+'!important;text-decoration:none!important;}'
  +'#__axReaderRoot img{max-width:100%!important;height:auto!important;border-radius:12px!important;margin:12px 0!important;}'
  +'#__axReaderRoot pre,#__axReaderRoot code{background:'+t.code+'!important;color:'+t.fg+'!important;border-radius:8px!important;padding:2px 6px!important;white-space:pre-wrap!important;font-family:ui-monospace,monospace!important;}'
  +'#__axReaderRoot blockquote{border-left:3px solid '+ac+'!important;margin:1em 0!important;padding:4px 0 4px 14px!important;color:'+t.sub+'!important;}'
  +'#__axReaderFab{position:fixed;right:14px;top:14px;z-index:2147483642;display:flex;gap:6px;}'
  +'#__axReaderFab button{height:34px;min-width:34px;padding:0 11px;border-radius:999px;border:1px solid '+t.bdr+';background:'+t.card+';color:'+t.fg+';font:700 13px/1 -apple-system,Roboto,sans-serif;box-shadow:0 6px 18px rgba(0,0,0,0.28);}'
  +'#__axReaderSheet{position:fixed;right:14px;top:56px;z-index:2147483643;width:min(296px,calc(100vw - 28px));padding:12px;border-radius:18px;border:1px solid '+t.bdr+';background:'+t.card+';color:'+t.fg+';font:500 12.5px/1.2 -apple-system,Roboto,sans-serif;box-shadow:0 14px 36px rgba(0,0,0,0.42);}'
  +'.__axRow{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:8px;}'
  +'.__axRow:last-child{margin-bottom:0;}'
  +'.__axLbl{color:'+t.sub+';font-size:12px;min-width:52px;}'
  +'.__axPills{display:flex;gap:5px;align-items:center;flex-wrap:wrap;justify-content:flex-end;}'
  +'.__axPills button{padding:6px 9px;border-radius:999px;border:1px solid '+t.bdr+';background:transparent;color:'+t.fg+';font:600 11.5px/1 -apple-system,Roboto,sans-serif;}'
  +'.__axPills button.__on{background:'+ac+';color:#fff;border-color:'+ac+';}'
  +'#__axSzVal{min-width:34px;text-align:center;font-weight:700;font-size:12px;color:'+t.fg+';}';
 sheet.querySelectorAll('[data-th]').forEach(function(b){b.classList.toggle('__on',b.getAttribute('data-th')===pref.theme);});
 sheet.querySelectorAll('[data-fn]').forEach(function(b){b.classList.toggle('__on',b.getAttribute('data-fn')===pref.font);});
 sheet.querySelectorAll('[data-lh]').forEach(function(b){b.classList.toggle('__on',Math.abs(parseFloat(b.getAttribute('data-lh'))-pref.lh)<0.05);});
 var sv=sheet.querySelector('#__axSzVal');if(sv)sv.textContent=pref.size+'px';
}

fab.querySelector('#__axRbAa').addEventListener('click',function(){sheet.style.display=sheet.style.display==='none'?'block':'none';});
fab.querySelector('#__axRbX').addEventListener('click',function(){window.location.reload();});
sheet.querySelectorAll('[data-th]').forEach(function(b){b.addEventListener('click',function(){pref.theme=b.getAttribute('data-th');savePref();applyStyle();});});
sheet.querySelectorAll('[data-fn]').forEach(function(b){b.addEventListener('click',function(){pref.font=b.getAttribute('data-fn');savePref();applyStyle();});});
sheet.querySelectorAll('[data-lh]').forEach(function(b){b.addEventListener('click',function(){pref.lh=parseFloat(b.getAttribute('data-lh'));savePref();applyStyle();});});
sheet.querySelector('#__axSzDec').addEventListener('click',function(){pref.size=Math.max(14,pref.size-2);savePref();applyStyle();});
sheet.querySelector('#__axSzInc').addEventListener('click',function(){pref.size=Math.min(28,pref.size+2);savePref();applyStyle();});

function updateProg(){
 var fill=document.getElementById('__axReaderProgFill');
 if(!fill)return;
 var maxScroll=Math.max(1,document.documentElement.scrollHeight-window.innerHeight);
 var pct=Math.max(0,Math.min(100,(window.scrollY/maxScroll)*100));
 fill.style.width=pct.toFixed(1)+'%';
}
window.addEventListener('scroll',updateProg,{passive:true});
applyStyle();
window.scrollTo(0,0);
updateProg();
return 'ok:'+mins;
}catch(e){return 'err';}
})()''';

  static String buildScript({String accentHex = '#0A84FF'}) {
    final safeHex = RegExp(r'^#[0-9a-fA-F]{6}$').hasMatch(accentHex) ? accentHex : '#0A84FF';
    return _templateJs.replaceAll('__AUREX_ACCENT_HEX__', safeHex);
  }

  static const String extractTextJs = r'''(function(){
try{
 var root=document.getElementById('__axReaderRoot')||document.querySelector('article')||document.querySelector('main,[role="main"]')||document.body;
 if(!root)return '';
 var parts=[];
 var nodes=root.querySelectorAll('h1,h2,h3,p,li,blockquote');
 if(nodes.length>0){
  for(var i=0;i<nodes.length&&parts.length<160;i++){
   var el=nodes[i];
   if(el.closest&&el.closest('#__axReaderFab,#__axReaderSheet,#__axReaderMeta,nav,footer,aside,script,style'))continue;
   var t=(el.innerText||'').replace(/\s+/g,' ').trim();
   if(t.length>=16)parts.push(t);
  }
 }
 if(!parts.length){
  var raw=(root.innerText||'').replace(/\s+/g,' ').trim();
  if(raw.length>=20)parts.push(raw.slice(0,24000));
 }
 return parts.join('\n').slice(0,32000);
}catch(e){return '';}
})()''';
}

class BookmarkValidator {
  static String? normalizeUrl(String raw) {
    var u = raw.trim();
    if (u.isEmpty) return null;
    if (!u.contains('://')) {
      if (u.contains(' ') || !u.contains('.')) return null;
      u = 'https://$u';
    }
    try {
      final uri = Uri.parse(u);
      final sch = uri.scheme.toLowerCase();
      if ((sch != 'http' && sch != 'https') || uri.host.isEmpty) return null;
      return uri.toString();
    } catch (_) {
      return null;
    }
  }
}
