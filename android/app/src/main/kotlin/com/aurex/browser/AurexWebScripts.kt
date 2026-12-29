package com.aurex.browser

/**
 * Modularized injected WebView JavaScript scripts extracted from [AurexWebViewFactory].
 * Keeps boot-time media/compat sniffing, blob download naming, reader mode, and article
 * extraction isolated for faster Kotlin incremental builds and cleaner maintenance.
 */
object AurexWebScripts {

    const val BLOB_DOWNLOAD_NAME_HOOK_JS = """(function(){
        try{
            if(window.__axBlobHooked)return;window.__axBlobHooked=1;
            var map=window.__axBlobNames=window.__axBlobNames||Object.create(null);
            var keys=[];
            function rec(href,dl){
                if(!href||!dl)return;
                if(typeof href!=='string'||!href.startsWith('blob:'))return;
                var name=String(dl).trim();if(!name)return;
                if(!(href in map)){keys.push(href);if(keys.length>24){delete map[keys.shift()];}}
                map[href]=name;
            }
            var origClick=HTMLAnchorElement.prototype.click;
            if(typeof origClick==='function'){
                HTMLAnchorElement.prototype.click=function(){
                    try{rec(this.href||this.getAttribute('href'),this.download||this.getAttribute('download'));}catch(e){}
                    return origClick.apply(this,arguments);
                };
            }
            document.addEventListener('click',function(ev){
                try{
                    var el=ev.target&&ev.target.closest?ev.target.closest('a[download]'):null;
                    if(el)rec(el.href||el.getAttribute('href'),el.download||el.getAttribute('download'));
                }catch(e){}
            },true);
        }catch(e){}
    })();"""


    const val HANDS_OFF_SNIFF_JS = """(function(){
try{
 if(window.__axHoSniff)return;window.__axHoSniff=1;
 var B=window.AurexFlutterMedia;
 if(!B||typeof B.onStreamFromOrigin!=='function')return;
 var seen={};
 function emit(u,k){
  if(!u||typeof u!=='string')return;
  var s=u.trim();
  if(s.indexOf('http')!==0||seen[s])return;
  seen[s]=1;
  try{B.onStreamFromOrigin(s,k||'MP4',-1,String(location.href||''),String(location.origin||''));}catch(e){}
 }
 function scan(el){
  if(!el)return;
  var s=el.currentSrc||el.getAttribute('src')||'';
  if(s&&s.indexOf('blob:')!==0){
   var k=/\.m3u8/i.test(s)?'HLS':(/\.mpd/i.test(s)?'DASH':(/\.webm/i.test(s)?'WEBM':'MP4'));
   emit(s,k);
  }
  var ss=el.querySelectorAll?el.querySelectorAll('source'):[];
  for(var i=0;i<ss.length;i++){
   var su=ss[i].src||ss[i].getAttribute('src')||'';
   if(su&&su.indexOf('blob:')!==0){
    var sk=/\.m3u8/i.test(su)?'HLS':(/\.mpd/i.test(su)?'DASH':(/\.webm/i.test(su)?'WEBM':'MP4'));
    emit(su,sk);
   }
  }
 }
 document.addEventListener('play',function(e){if(e&&e.target&&(e.target.tagName==='VIDEO'||e.target.tagName==='AUDIO'))scan(e.target);},true);
 document.addEventListener('loadedmetadata',function(e){if(e&&e.target&&(e.target.tagName==='VIDEO'||e.target.tagName==='AUDIO'))scan(e.target);},true);
}catch(e){}
})();"""

    const val CHROME_COMPAT_AND_SNIFF_JS = """(function(){
try{
 if(typeof window.chrome==='undefined'){
  Object.defineProperty(window,'chrome',{value:{app:{isInstalled:false},runtime:{},csi:function(){return {};},loadTimes:function(){return {};}},writable:true,configurable:true,enumerable:true});
 }
}catch(e){}
try{
 if(window.__axSniff)return;window.__axSniff=1;
 var seen={},hlsSent={};
 var B=window.AurexFlutterMedia;
 if(!B)return;
 function abs(u){try{return new URL(u,document.baseURI).href;}catch(e){return String(u||'');}}
 function frameHref(){try{return String(location.href||'');}catch(e){return '';}}
 function frameOrigin(){try{var o=String(location.origin||'');return o.indexOf('http')===0?o:'';}catch(e){return '';}}
 function isChunk(u){
  var p=String(u||'').toLowerCase().split('#')[0].split('?')[0];
  if(/\.(ts|m4s|cmfv|cmfa|vtt|srt|jpg|jpeg|png|gif|gifv|webp|apng|lottie|svg|css|js|woff2?|ttf|otf)$/.test(p))return true;
  if(/\/(seg|segment|chunk|frag|slice)[-_]?\d+/i.test(p)||/\/init\.mp4$/i.test(p))return true;
  return false;
 }
 function isUnwantedUrl(u){
  var l=String(u||'').toLowerCase();
  if(/tenor\.com|giphy\.com|gfycat\.com|klipy\.co|twimg\.com\/tweet_video|doubleclick\.net|googlesyndication\.com|imasdk\.googleapis\.com|teads\.tv|taboola\.com|outbrain\.com|criteo\.com|innovid\.com/.test(l))return true;
  if(/\/(ads|adserver|vast|vpaid)\//.test(l))return true;
  if(/(?:^|[\/_\-.?&])(sfx|sound[-_]?effects?|ui[-_]?sounds?|click[-_]?sounds?|notification[-_]?sound|hover[-_]?sound|pop[-_]?sound|ui[-_]?chime|chime[-_]?sound|ui[-_]?ding|ding[-_]?(?:sound|sfx)|beep[-_]?(?:sound|sfx)|whoosh[-_]?(?:sound|sfx)|storyboard|sprite[-_]?(?:sheet|anim|thumb|preview)|hover[-_]?preview|thumb[-_]?preview|mini[-_]?preview|vpreview|preroll|pre[-_]?roll|midroll|postroll|ad[-_]?video|ad[-_]?break|vast[-_]?(?:ad|tag|video|xml)|vpaid|hero[-_]?bg|bg[-_]?video|background[-_]?video|ambient[-_]?(?:bg|video|loop)|decorative[-_]?(?:vid|video|bg|loop|anim)|banner[-_]?vid|banner[-_]?video|lottie|(?:loading|ui)[-_]?(?:spinner|loader)|(?:spinner|loader|skeleton|placeholder)[-_]?(?:anim|vid|video|bg|loop|ui)|avatar[-_]?(?:loop|anim|vid|video|clip)|sticker[-_]?(?:pack|anim|loop|vid)|emoji[-_]?(?:anim|loop|vid)|promo[-_]?(?:vid|video|bg|loop)|marketing[-_]?(?:vid|video|bg|loop)|homepage[-_]?(?:vid|video|bg|loop)|landing[-_]?(?:vid|video|bg|loop)|teaser[-_]?(?:vid|video|clip|loop)|reel[-_]?preview|card[-_]?preview|hover[-_]?(?:vid|video)|gifv?)(?:[\/_\-.?&#]|$)/.test(l))return true;
  return false;
 }
 function isSkippableSniffUrl(u){
  var p=String(u||'').toLowerCase().split('#')[0].split('?')[0];
  return /\.(js|mjs|css|svg|woff2?|ttf|otf|ico|html|htm|vtt|srt)$/.test(p);
 }
 function kindOf(u){
  var l=String(u||'').toLowerCase();
  if(/\.m3u8(\?|#|$)|format=m3u8|mpegurl|\/master\.txt(\?|$)|\/playlist\.m3u/.test(l))return 'HLS';
  if(/\.mpd(\?|#|$)|format=mpd|dash\+xml/.test(l))return 'DASH';
  if(/\.(mp4|m4v|mov|mkv)(\?|#|$)|mime=video(%2f|\/)mp4/.test(l))return 'MP4';
  if(/\.webm(\?|#|$)|mime=video(%2f|\/)webm/.test(l))return 'WEBM';
  if(/\.(mp3|m4a|aac|ogg|oga|opus|flac|wav)(\?|#|$)|mime=audio(%2f|\/)/.test(l))return 'AUDIO';
  return '';
 }
 function report(u,k,sz){
  try{
   u=abs(u);
   if(!u||u.indexOf('http')!==0||isChunk(u)||isUnwantedUrl(u))return;
   if(seen[u]&&!(sz>0&&seen[u]<2))return;
   seen[u]=sz>0?2:1;
   var fr=frameHref(),fo=frameOrigin();
   if(B.onStreamFromOrigin)B.onStreamFromOrigin(u,k||'MP4',sz||-1,fr,fo);
   else if(B.onStreamFrom)B.onStreamFrom(u,k||'MP4',sz||-1,fr);
   else B.onStream(u,k||'MP4',sz||-1);
  }catch(e){}
 }
 function captureYtPlayerJson(u,txt){
  try{
   if(!txt||txt.length<200||txt.length>900000)return;
   if(u.indexOf('/youtubei/v1/player')<0)return;
   var d=JSON.parse(txt);
   if(d&&d.videoDetails&&d.videoDetails.videoId){
    window.__axYtPlayerResp=d;
    var hls=d.streamingData&&d.streamingData.hlsManifestUrl;
    if(hls&&typeof hls==='string'&&hls.indexOf('http')===0)report(hls,'HLS',-1);
   }
  }catch(e){}
 }
 function inspectJsonMedia(u,txt){
  try{
   if(!txt||txt.length<20||txt.length>140000)return;
   var su=String(u||'');
   if(/googlevideo\.com|youtube\.com|youtu\.be|google-analytics|doubleclick|sentry|datadog|segment\.io|amplitude|mixpanel/i.test(su))return;
   if(txt.indexOf('http')<0)return;
   if(txt.indexOf('.m3u8')<0&&txt.indexOf('.mpd')<0&&txt.indexOf('.mp4')<0&&txt.indexOf('.webm')<0)return;
   var hasCtx=hasActiveMsePlayer()||!!(document.querySelector&&document.querySelector('video'))||/video|stream|media|play|watch|clip|episode|manifest|source|config/i.test(su);
   if(!hasCtx)return;
   var norm=txt.replace(/\\\//g,'/');
   var ms=norm.match(/https?:\/\/[^"'\s<>\\]+\.(?:m3u8|mpd|mp4|webm)(?:\?[^"'\s<>\\]*)?/gi);
   if(!ms)return;
   for(var i=0;i<ms.length&&i<8;i++){
    var cand=ms[i];
    var k=kindOf(cand);
    if(k)report(cand,k,-1);
   }
  }catch(e){}
 }
 function inferHlsHeight(res,name,vUrl,bw){
  var h=0;
  if(res){
   var rm=String(res).match(/(\d+)\s*[xX]\s*(\d+)/);
   if(rm){var w=parseInt(rm[1],10)||0,rh=parseInt(rm[2],10)||0;h=(w>0&&rh>0)?Math.min(w,rh):(rh||w);}
  }
  if(h<144&&name){
   var ns=String(name).toLowerCase();
   var nm=ns.match(/(2160|1440|1080|720|540|480|360|240|144)p?/);
   if(nm)h=parseInt(nm[1],10)||0;
   else if(/4k|uhd/.test(ns))h=2160;
   else if(/2k|qhd/.test(ns))h=1440;
   else if(/fhd|full\s*hd/.test(ns))h=1080;
   else if(/\bhd\b/.test(ns))h=720;
  }
  if(h<144&&vUrl){
   var um=String(vUrl).match(/(?:^|[^0-9])(2160|1440|1080|720|540|480|360|240|144)p?(?:[^0-9]|$)/i);
   if(um)h=parseInt(um[1],10)||0;
  }
  if(h<144&&bw>0){
   h=bw>=12000000?2160:(bw>=7500000?1440:(bw>=3800000?1080:(bw>=1800000?720:(bw>=800000?480:360))));
  }
  return h;
 }
 function parseHlsMasterVariants(baseUrl,txt){
  var out=[],seen={},lines=String(txt||'').split(/\r?\n/);
  for(var i=0;i<lines.length;i++){
   var ln=lines[i].trim();
   if(ln.indexOf('#EXT-X-STREAM-INF:')!==0)continue;
   var attr=ln.slice(18);
   var resM=attr.match(/RESOLUTION\s*=\s*(\d+[xX]\d+)/i);
   var bwM=attr.match(/(?:AVERAGE-)?BANDWIDTH\s*=\s*(\d+)/i);
   var nameM=attr.match(/NAME\s*=\s*"([^"]+)"/i)||attr.match(/NAME\s*=\s*([^,\s]+)/i);
   var vUrl='';
   for(var j=i+1;j<lines.length;j++){
    var nl=lines[j].trim();
    if(!nl)continue;
    if(nl.charAt(0)==='#')continue;
    try{vUrl=new URL(nl,baseUrl).href;}catch(e){vUrl=nl;}
    i=j;break;
   }
   if(!vUrl)continue;
   var bw=bwM?(parseInt(bwM[1],10)||0):0;
   var h=inferHlsHeight(resM?resM[1]:'',nameM?nameM[1]:'',vUrl,bw);
   if(h>=144&&!seen[h]){
    seen[h]=1;
    out.push({h:h,bw:bw,url:vUrl});
   }
  }
  out.sort(function(a,b){return b.h-a.h;});
  return out;
 }
 function inspectManifest(u,txt){
  try{
   if(!txt||txt.length<7)return false;
   var head=txt.slice(0,256).replace(/^[\uFEFF\s]+/,'');
   u=abs(u);
   if(u.indexOf('http')!==0)return false;
   if(head.indexOf('#EXTM3U')===0&&(txt.indexOf('#EXT-X-STREAM-INF')>=0||txt.indexOf('#EXTINF')>=0)){
    if(txt.indexOf('#EXT-X-STREAM-INF')>=0){
     var vars=parseHlsMasterVariants(u,txt);
     if(vars.length>0){
      window.__axHlsMaster={url:u,variants:vars,ts:Date.now()};
     }
    }
    if(!hlsSent[u]){
     hlsSent[u]=1;
     var fr=frameHref(),fo=frameOrigin();
     if(B.onHlsManifestFromOrigin)B.onHlsManifestFromOrigin(u,txt,fr,fo);
     else if(B.onHlsManifestFrom)B.onHlsManifestFrom(u,txt,fr);
     else B.onHlsManifest(u,txt);
    }
    return true;
   }
   if((head.indexOf('<MPD')>=0||head.indexOf('<?xml')===0)&&txt.indexOf('</MPD>')>=0){
    if(!hlsSent[u]){
     hlsSent[u]=1;
     var fr2=frameHref(),fo2=frameOrigin();
     if(B.onDashManifestFromOrigin)B.onDashManifestFromOrigin(u,txt,fr2,fo2);
     else if(B.onDashManifestFrom)B.onDashManifestFrom(u,txt,fr2);
     else if(B.onDashManifest)B.onDashManifest(u,txt);
     else report(u,'DASH',-1);
    }
    return true;
   }
  }catch(e){}
  return false;
 }
 var __axMseSeen=false;
 function hasActiveMsePlayer(){
  try{
   if(__axMseSeen)return true;
   if(window.Hls||window.shaka||window.dashjs||window.jwplayer||window.videojs||window.Artplayer||window.Clappr||window.flowplayer||window.THEOplayer||window.bitmovin||window.DPlayer)return true;
   var vs=document.querySelectorAll?document.querySelectorAll('video'):[];
   for(var i=0;i<vs.length;i++){var s=vs[i].currentSrc||vs[i].src||'';if(s.indexOf('blob:')===0)return true;}
  }catch(e){}
  return false;
 }
 function sniffBinaryMagic(u,bytes,cl){
  try{
   if(!bytes||bytes.length<8)return false;
   if(bytes[0]===0x23&&bytes[1]===0x45&&bytes[2]===0x58&&bytes[3]===0x54&&bytes[4]===0x4D&&bytes[5]===0x33&&bytes[6]===0x55){report(u,'HLS',-1);return true;}
   if(bytes[4]===0x66&&bytes[5]===0x74&&bytes[6]===0x79&&bytes[7]===0x70&&(cl<0||cl>=163840)){report(u,'MP4',cl);return true;}
   if(bytes[0]===0x1A&&bytes[1]===0x45&&bytes[2]===0xDF&&bytes[3]===0xA3&&(cl<0||cl>=163840)){report(u,'WEBM',cl);return true;}
  }catch(e){}
  return false;
 }
 function readRespHeadBytes(resp,maxBytes,cb){
  try{
   var c=resp.clone();
   if(!c.body||typeof c.body.getReader!=='function')return;
   var reader=c.body.getReader();
   reader.read().then(function(res){
    try{reader.cancel();}catch(e){}
    if(res&&res.value&&res.value.byteLength>=8){
     cb(res.value.subarray(0,Math.min(maxBytes,res.value.byteLength)));
    }
   }).catch(function(){});
  }catch(e){}
 }
 function shouldSniffBody(u,ct,cl){
  if(cl>520000)return false;
  var su=String(u||'');
  if(ct&&(ct.indexOf('mpegurl')>=0||ct.indexOf('dash+xml')>=0))return true;
  if(/googlevideo\.com|ytimg\.com|ggpht\.com|\/videoplayback|\/youtubei\//i.test(su))return false;
  if(ct&&(ct.indexOf('javascript')>=0||ct.indexOf('text/css')>=0||ct.indexOf('text/html')>=0||ct.indexOf('application/json')>=0||ct.indexOf('font/')===0||ct.indexOf('video/')===0||ct.indexOf('audio/')===0||ct.indexOf('protobuf')>=0||ct.indexOf('grpc')>=0))return false;
  var hasHint=/m3u8|mpd|master|playlist|hls|manifest|index[-_]v|chunklist|dash|m3u/i.test(su);
  var mse=hasActiveMsePlayer();
  if(!hasHint&&!mse)return false;
  if(!isSkippableSniffUrl(u)&&(!ct||ct.indexOf('text/plain')>=0||ct.indexOf('application/xml')>=0||ct.indexOf('text/xml')>=0||ct.indexOf('application/vnd.')>=0)){
   return hasHint||(cl<0||cl<=260000);
  }
  if(!isSkippableSniffUrl(u)&&ct.indexOf('octet-stream')>=0){
   return hasHint||(mse&&(cl<0||cl<=260000));
  }
  if(ct.indexOf('image/')===0&&(hasHint||(mse&&!isSkippableSniffUrl(u)))&&(cl<0||cl<=200000))return true;
  return false;
 }
 function readRespTextBounded(resp,maxBytes,cb){
  try{
   var c=resp.clone();
   if(c.body&&typeof c.body.getReader==='function'&&typeof TextDecoder!=='undefined'){
    var reader=c.body.getReader(),dec=new TextDecoder('utf-8'),got=0,out='';
    (function pump(){
     reader.read().then(function(res){
      if(res.done){if(out)cb(out);return;}
      var v=res.value;
      if(v&&v.byteLength){
       got+=v.byteLength;
       if(got>maxBytes){try{reader.cancel();}catch(e){}return;}
       out+=dec.decode(v,{stream:true});
      }
      pump();
     }).catch(function(){});
    })();
   }else{
    c.text().then(function(t){if(t&&t.length<=maxBytes)cb(t);}).catch(function(){});
   }
  }catch(e){}
 }
 function decodeXhrText(x){
  try{
   if(!x.responseType||x.responseType==='text')return x.responseText||'';
   if(x.responseType==='arraybuffer'&&x.response&&x.response.byteLength>0&&x.response.byteLength<=260000&&typeof TextDecoder!=='undefined'){
    return new TextDecoder('utf-8').decode(new Uint8Array(x.response));
   }
  }catch(e){}
  return '';
 }
 var DECO_RE=/(hero[-_]?bg|bg[-_]?vid|background[-_]?vid|ambient[-_]?(?:bg|vid|loop)|decorat|banner[-_]?vid|showcase|promo[-_]?(?:bg|vid)|feature[-_]?vid|marquee|lottie|spinner|loader|avatar[-_]?(?:loop|anim|vid)|sticker[-_]?(?:anim|loop)|emoji[-_]?(?:anim|loop)|hover[-_]?preview|thumb[-_]?preview|mini[-_]?preview|inline[-_]?preview|feed[-_]?preview|gif[-_]?(?:player|loop|wrap)|ad[-_]?container|ad[-_]?slot|mockup|illustration|sfx|chime|click[-_]?sound)/i;
 function isYtBrowseFeed(){
  try{
   if(window.__axIsYtBrowseFeed)return !!window.__axIsYtBrowseFeed();
   var h=(location.hostname||'').toLowerCase();
   if(h==='music.youtube.com')return false;
   if(h!=='youtube.com'&&h!=='m.youtube.com'&&h!=='www.youtube.com'&&!h.endsWith('.youtube.com'))return false;
   var p=(location.pathname||'/').toLowerCase();
   return !(p.indexOf('/watch')===0||p.indexOf('/shorts')===0||p.indexOf('/live')===0||p.indexOf('/embed')===0||p.indexOf('/clip')===0);
  }catch(e){return false;}
 }
 function isDecorativeMediaEl(el){
  try{
   if(!el)return true;
   if(el.getAttribute&&((el.getAttribute('aria-hidden')==='true')||el.getAttribute('role')==='presentation'||el.getAttribute('role')==='none'||el.getAttribute('role')==='img'))return true;
   var isAud=el.tagName==='AUDIO';
   var clsId=(String(el.className||'')+' '+String(el.id||'')+' '+String(el.currentSrc||el.src||''));
   if(DECO_RE.test(clsId))return true;
   var dur=(isFinite(el.duration)&&el.duration>0)?el.duration:-1;
   if(isAud){
    if(el.muted||el.volume<0.01)return true;
    if(dur>0&&dur<5.0&&!el.__axUserEngaged)return true;
    return false;
   }
   if(isYtBrowseFeed())return true;
   if(el.closest&&el.closest('ytm-video-preview,ytm-video-preview-renderer,ytd-video-preview,#inline-preview-player,.ytm-inline-preview-player'))return true;
   var mp=document.getElementById('movie_player')||document.getElementById('shorts-player');
   if(mp&&mp.contains&&mp.contains(el)){
    if(mp.classList&&(mp.classList.contains('ad-showing')||mp.classList.contains('ad-interrupting')))return true;
    if(el.closest&&el.closest('ytm-rich-item-renderer,ytm-video-with-context-renderer,ytm-compact-video-renderer,ytd-rich-item-renderer'))return true;
    return false;
   }
   var hasCtrl=!!(el.controls||(el.closest&&el.closest('.html5-video-player,.jwplayer,.video-js,video-js,.plyr,.artplayer-app,.dplayer,.xgplayer,.shaka-video-container,.clappr-player,[data-plyr],.vjs-tech,mux-player,media-controller,[data-testid*="videoplayer" i],[class*="video-player" i]')));
   var noAudio=(typeof el.webkitAudioDecodedByteCount==='number'&&el.currentTime>1.0&&el.webkitAudioDecodedByteCount===0);
   var silent=!!(el.muted||el.volume<0.01||noAudio);
   if(silent&&!el.__axUserEngaged)return true;
   if(!hasCtrl&&silent)return true;
   if(dur>0&&dur<10.0&&!(hasCtrl&&!silent))return true;
   var st=window.getComputedStyle?getComputedStyle(el):null;
   if(st&&(st.display==='none'||st.visibility==='hidden'||parseFloat(st.opacity)<0.08))return true;
   if(st&&st.pointerEvents==='none'&&!hasCtrl)return true;
   if(st&&silent&&!hasCtrl&&(parseInt(st.zIndex,10)<0||st.position==='fixed'))return true;
   var r=el.getBoundingClientRect?el.getBoundingClientRect():null;
   if(r&&(r.width<220||r.height<130))return true;
   var p=el.parentElement,steps=0;
   while(p&&steps<4){
    var pt=p.tagName;
    if(!hasCtrl&&silent&&(pt==='HEADER'||pt==='NAV'||pt==='FOOTER'))return true;
    if(DECO_RE.test(String(p.className||'')+' '+String(p.id||''))&&!hasCtrl)return true;
    p=p.parentElement;steps++;
   }
  }catch(e){}
  return false;
 }
 window.__axIsDecoMedia=isDecorativeMediaEl;
 function isDecorativeForDownload(el){
  try{
   if(!el)return true;
   if(el.getAttribute&&((el.getAttribute('aria-hidden')==='true')||el.getAttribute('role')==='presentation'||el.getAttribute('role')==='none'||el.getAttribute('role')==='img'))return true;
   var clsId=(String(el.className||'')+' '+String(el.id||'')+' '+String(el.currentSrc||el.src||''));
   if(DECO_RE.test(clsId))return true;
   var dur=(isFinite(el.duration)&&el.duration>0)?el.duration:-1;
   if(el.tagName==='AUDIO'){
    if(dur>0&&dur<4.0)return true;
    return false;
   }
   if(isYtBrowseFeed())return true;
   if(el.closest&&el.closest('ytm-video-preview,ytm-video-preview-renderer,ytd-video-preview,#inline-preview-player,.ytm-inline-preview-player'))return true;
   var mp=document.getElementById('movie_player')||document.getElementById('shorts-player');
   if(mp&&mp.contains&&mp.contains(el)){
    if(mp.classList&&(mp.classList.contains('ad-showing')||mp.classList.contains('ad-interrupting')))return true;
    return false;
   }
   if(dur>0&&dur<4.0)return true;
   var st=window.getComputedStyle?getComputedStyle(el):null;
   if(st&&(st.display==='none'||st.visibility==='hidden'))return true;
   var r=el.getBoundingClientRect?el.getBoundingClientRect():null;
   if(r&&(r.width>0||r.height>0)&&(r.width<140||r.height<90))return true;
  }catch(e){}
  return false;
 }
 function scanEl(v){
  try{
   if(isDecorativeForDownload(v))return;
   var defKind=v.tagName==='AUDIO'?'AUDIO':'MP4';
   var s=v.currentSrc||v.getAttribute('src')||'';
   if(s&&s.indexOf('blob:')!==0)report(s,kindOf(s)||defKind,-1);
   var srcs=v.querySelectorAll?v.querySelectorAll('source'):[];
   for(var i=0;i<srcs.length;i++){
    var su=srcs[i].src||srcs[i].getAttribute('src');
    var tp=String(srcs[i].getAttribute('type')||'').toLowerCase();
    var sk=kindOf(su)||(tp.indexOf('mpegurl')>=0?'HLS':(tp.indexOf('dash+xml')>=0?'DASH':(tp.indexOf('audio/')===0?'AUDIO':(tp.indexOf('webm')>=0?'WEBM':defKind))));
    if(su&&su.indexOf('blob:')!==0)report(su,sk,-1);
   }
  }catch(e){}
 }
 function scanPageMetadata(){
  try{
   var metas=document.querySelectorAll?document.querySelectorAll('meta[property^="og:video"],meta[property^="og:audio"],meta[name="twitter:player:stream"]'):[];
   for(var i=0;i<metas.length;i++){
    var c=metas[i].getAttribute('content')||'';
    if(c&&c.indexOf('http')===0){
     var k=kindOf(c);
     if(k)report(c,k,-1);
    }
   }
   var lds=document.querySelectorAll?document.querySelectorAll('script[type="application/ld+json"]'):[];
   for(var j=0;j<lds.length&&j<12;j++){
    var txt=lds[j].textContent||'';
    if(txt.indexOf('VideoObject')<0&&txt.indexOf('AudioObject')<0)continue;
    var ms=txt.match(/"contentUrl"\s*:\s*"(https?:\\?\/\\?\/[^"]+)"/g)||[];
    for(var m=0;m<ms.length;m++){
     var u=ms[m].replace(/^"contentUrl"\s*:\s*"/, '').replace(/"$/, '').replace(/\\\//g,'/');
     var mk=kindOf(u)||(txt.indexOf('AudioObject')>=0?'AUDIO':'MP4');
     if(u.indexOf('http')===0)report(u,mk,-1);
    }
   }
  }catch(e){}
 }
 function scanRoot(root,depth){
  if(!root||depth>3)return;
  try{
   if(depth===0)scanPageMetadata();
   var vs=root.querySelectorAll?root.querySelectorAll('video,audio'):[];
   for(var i=0;i<vs.length;i++)scanEl(vs[i]);
   if(depth>2)return;
   var hosts=root.querySelectorAll?root.querySelectorAll('ytd-player,shreddit-player,media-player,media-controller,mux-player,vimeo-player,vidstack-player,video-js,jwplayer,plyr-player,brightcove-player,cloudflare-stream,wistia-player'):[];
   for(var j=0;j<hosts.length&&j<28;j++){if(hosts[j].shadowRoot)scanRoot(hosts[j].shadowRoot,depth+1);}
   if(depth===0&&root.querySelectorAll){
    var frms=root.querySelectorAll('iframe');
    for(var f=0;f<frms.length&&f<12;f++){try{if(frms[f].contentDocument)scanRoot(frms[f].contentDocument,depth+1);}catch(e){}}
   }
  }catch(e){}
 }
 function scanTubeGlobals(){
  try{
   if(window.html5player){
    var hp=window.html5player;
    var hls=(typeof hp.getHLS==='function'?hp.getHLS():hp.url_hls)||'';
    var hi=(typeof hp.getVideoUrlHigh==='function'?hp.getVideoUrlHigh():hp.url_high)||'';
    var lo=(typeof hp.getVideoUrlLow==='function'?hp.getVideoUrlLow():hp.url_low)||'';
    if(hls)report(hls,'HLS',-1);
    if(hi)report(hi,'MP4',-1);
    if(lo)report(lo,'MP4',-1);
   }
   if(window.html5player||window.initials||window.stream_data||window.player_data||window.video_sources||document.querySelector('video')){
    var keys=Object.keys(window);
    for(var i=0;i<keys.length;i++){
     var k=keys[i];
     if(k.indexOf('flashvars')===0){
      var fv=window[k];
      if(fv&&typeof fv==='object'){
       if(Array.isArray(fv.mediaDefinitions)){
        for(var m=0;m<fv.mediaDefinitions.length;m++){
         var md=fv.mediaDefinitions[m];
         if(md&&md.videoUrl&&typeof md.videoUrl==='string'&&md.videoUrl.indexOf('http')===0){
          var fmt=String(md.format||'').toLowerCase();
          if(fmt==='hls'||md.videoUrl.indexOf('.m3u8')>=0)report(md.videoUrl,'HLS',-1);
          else if(fmt==='mp4'||md.videoUrl.indexOf('.mp4')>=0)report(md.videoUrl,'MP4',-1);
         }
        }
       }
       ['video_url','video_alt_url','video_alt_url2','video_alt_url3','video_alt_url4'].forEach(function(pk){
        var vu=fv[pk];
        if(typeof vu==='string'&&vu.indexOf('http')===0&&vu.indexOf('function/0/')!==0){
         report(vu,kindOf(vu)||'MP4',-1);
        }
       });
      }
     }
    }
   }
   var xSourcesList=[];
   if(window.initials){
    if(window.initials.xplayerSettings&&window.initials.xplayerSettings.sources)xSourcesList.push(window.initials.xplayerSettings.sources);
    if(window.initials.videoModel&&window.initials.videoModel.sources)xSourcesList.push(window.initials.videoModel.sources);
   }
   xSourcesList.forEach(function(xsrc){
    if(!xsrc||typeof xsrc!=='object')return;
    if(xsrc.hls&&typeof xsrc.hls==='object'){
     Object.keys(xsrc.hls).forEach(function(ck){
      var hObj=xsrc.hls[ck];
      if(typeof hObj==='string'&&hObj.indexOf('http')===0)report(hObj,'HLS',-1);
      else if(hObj&&typeof hObj==='object'){
       if(hObj.url)report(hObj.url,'HLS',-1);
       if(hObj.fallback)report(hObj.fallback,'HLS',-1);
      }
     });
    }
    ['standard','mp4','download'].forEach(function(bk){
     var blk=xsrc[bk];if(!blk||typeof blk!=='object')return;
     function walkStd(node){
      if(!node)return;
      if(typeof node==='string'&&node.indexOf('http')===0){report(node,kindOf(node)||'MP4',-1);return;}
      if(Array.isArray(node)){node.forEach(walkStd);return;}
      if(typeof node==='object'){
       if(node.url&&typeof node.url==='string')report(node.url,kindOf(node.url)||'MP4',-1);
       if(node.fallback&&typeof node.fallback==='string')report(node.fallback,kindOf(node.fallback)||'MP4',-1);
       Object.keys(node).forEach(function(nk){if(nk!=='url'&&nk!=='fallback')walkStd(node[nk]);});
      }
     }
     walkStd(blk);
    });
   });
   ['stream_data','player_data','video_sources'].forEach(function(gk){
    var obj=window[gk];
    if(!obj||typeof obj!=='object')return;
    var vals=Array.isArray(obj)?obj:Object.values(obj);
    for(var vi=0;vi<vals.length&&vi<12;vi++){
     var v=vals[vi];
     var cand=typeof v==='string'?v:(Array.isArray(v)?v[0]:(v&&(v.file||v.src||v.url)));
     if(typeof cand==='string'&&cand.indexOf('http')===0)report(cand,kindOf(cand)||'HLS',-1);
    }
   });
   var dEls=document.querySelectorAll?document.querySelectorAll('[data-video-url],[data-hls],[data-m3u8],[data-stream]'):[];
   for(var di=0;di<dEls.length&&di<10;di++){
    var de=dEls[di];
    ['data-video-url','data-hls','data-m3u8','data-stream'].forEach(function(ak){
     var av=de.getAttribute(ak)||'';
     if(av.indexOf('http')===0)report(av,kindOf(av)||(ak.indexOf('hls')>=0||ak.indexOf('m3u8')>=0?'HLS':'MP4'),-1);
    });
   }
  }catch(e){}
 }
 function scanPlayers(){
  try{
   scanTubeGlobals();
   if(typeof window.jwplayer==='function'){
    var jp=window.jwplayer(),it=jp&&jp.getPlaylistItem?jp.getPlaylistItem():null;
    if(it){
     if(it.file)report(it.file,kindOf(it.file)||'MP4',-1);
     if(Array.isArray(it.sources))it.sources.forEach(function(s){if(s&&s.file)report(s.file,kindOf(s.file)||'MP4',-1);});
    }
   }
   if(window.videojs&&typeof window.videojs.getAllPlayers==='function'){
    (window.videojs.getAllPlayers()||[]).forEach(function(pl){
     var u=pl&&pl.currentSrc?pl.currentSrc():'';
     if(u&&u.indexOf('blob:')!==0)report(u,kindOf(u)||'MP4',-1);
     if(pl&&pl.mediainfo&&Array.isArray(pl.mediainfo.sources)){
      pl.mediainfo.sources.forEach(function(s){if(s&&s.src&&s.src.indexOf('http')===0)report(s.src,kindOf(s.src)||(String(s.type||'').indexOf('mpegurl')>=0?'HLS':'MP4'),-1);});
     }
    });
   }
   if(window.Artplayer&&Array.isArray(window.Artplayer.instances)){
    window.Artplayer.instances.forEach(function(ap){var u=ap&&ap.option&&ap.option.url;if(u)report(u,kindOf(u)||'MP4',-1);});
   }
   if(window.dp&&window.dp.options&&window.dp.options.video&&window.dp.options.video.url){
    report(window.dp.options.video.url,kindOf(window.dp.options.video.url)||'MP4',-1);
   }
   if(window.THEOplayer&&Array.isArray(window.THEOplayer.players)){
    window.THEOplayer.players.forEach(function(tp){
     try{
      var s=tp&&tp.source&&tp.source.sources;
      if(Array.isArray(s))s.forEach(function(it){if(it&&it.src)report(it.src,kindOf(it.src)||'HLS',-1);});
      else if(s&&s.src)report(s.src,kindOf(s.src)||'HLS',-1);
     }catch(e){}
    });
   }
   if(window.mejs&&window.mejs.players){
    Object.values(window.mejs.players).forEach(function(mp){
     try{var u=mp&&mp.media&&mp.media.src;if(u&&u.indexOf('blob:')!==0)report(u,kindOf(u)||'MP4',-1);}catch(e){}
    });
   }
   if(window.Plyr&&document.querySelectorAll){
    document.querySelectorAll('.plyr video,.plyr audio').forEach(scanEl);
   }
   if(window.Clappr&&document.querySelectorAll){
    document.querySelectorAll('[data-player] video,.clappr-player video').forEach(scanEl);
   }
   if(window.Hls&&window.Hls.prototype&&window.Hls.prototype.loadSource&&!window.Hls.prototype.loadSource.__ax){
    var oLs=window.Hls.prototype.loadSource;
    window.Hls.prototype.loadSource=function(u){
     try{
      window.__axHlsInst=this;
      if(typeof u==='string')report(u,'HLS',-1);
      if(this&&typeof this.on==='function'&&!this.__axLvlHook){
       this.__axLvlHook=1;
       var selfHls=this;
       var syncLvls=function(){
        try{
         var lvls=selfHls.levels;
         if(!Array.isArray(lvls)||lvls.length<2)return;
         var mUrl=(typeof selfHls.url==='string'&&selfHls.url)?abs(selfHls.url):(typeof u==='string'?abs(u):'');
         if(!mUrl||mUrl.indexOf('http')!==0)return;
         var lines=['#EXTM3U'],vars=[],seenH={};
         for(var li=0;li<lvls.length;li++){
          var lv=lvls[li];if(!lv)continue;
          var lu=Array.isArray(lv.url)?(lv.url[0]||''):(lv.url||lv.uri||'');
          if(!lu)continue;
          var bw=(lv.bitrate|0)||0;
          var h=(lv.height|0)||inferHlsHeight('',lv.name||'',lu,bw);
          var w=(lv.width|0)||(h>0?Math.round(h*16/9):0);
          var inf='#EXT-X-STREAM-INF:BANDWIDTH='+(bw>0?bw:1000000);
          if(w>0&&h>0)inf+=',RESOLUTION='+w+'x'+h;
          if(lv.name)inf+=',NAME="'+String(lv.name).replace(/"/g,'')+'"';
          lines.push(inf);
          lines.push(lu);
          if(h>=144&&!seenH[h]){seenH[h]=1;vars.push({h:h,bw:bw,url:lu});}
         }
         if(vars.length>0){
          vars.sort(function(a,b){return b.h-a.h;});
          window.__axHlsMaster={url:mUrl,variants:vars,ts:Date.now()};
         }
         if(lines.length>2){
          var syn=lines.join('\n');
          if(!hlsSent[mUrl+'#ax']){
           hlsSent[mUrl+'#ax']=1;
           var fr=frameHref(),fo=frameOrigin();
           if(B.onHlsManifestFromOrigin)B.onHlsManifestFromOrigin(mUrl,syn,fr,fo);
           else if(B.onHlsManifestFrom)B.onHlsManifestFrom(mUrl,syn,fr);
           else B.onHlsManifest(mUrl,syn);
          }
         }
        }catch(e){}
       };
       this.on('hlsManifestParsed',syncLvls);
       this.on('hlsLevelsUpdated',syncLvls);
      }
     }catch(e){}
     return oLs.apply(this,arguments);
    };
    window.Hls.prototype.loadSource.__ax=1;
   }
   if(window.shaka&&window.shaka.Player&&window.shaka.Player.prototype&&window.shaka.Player.prototype.load&&!window.shaka.Player.prototype.load.__ax){
    var oSh=window.shaka.Player.prototype.load;
    window.shaka.Player.prototype.load=function(u){if(typeof u==='string')report(u,kindOf(u)||'DASH',-1);return oSh.apply(this,arguments);};
    window.shaka.Player.prototype.load.__ax=1;
   }
   if(window.dashjs&&window.dashjs.MediaPlayer&&!window.__axDashHooked){
    window.__axDashHooked=1;
    var oDash=window.dashjs.MediaPlayer;
    window.dashjs.MediaPlayer=function(){
     var inst=oDash.apply(this,arguments);
     try{
      if(inst&&inst.attachSource&&!inst.attachSource.__ax){
       var oAs=inst.attachSource;
       inst.attachSource=function(u){if(typeof u==='string')report(u,'DASH',-1);return oAs.apply(this,arguments);};
       inst.attachSource.__ax=1;
      }
     }catch(e){}
     return inst;
    };
   }
   if(window.performance&&performance.getEntriesByType){
    var es=performance.getEntriesByType('resource')||[];
    for(var i=es.length-1;i>=0&&i>=es.length-90;i--){var n=es[i]&&es[i].name;var k=kindOf(n);if(k)report(n,k,-1);}
   }
  }catch(e){}
 }
 if(window.fetch&&!window.fetch.__ax){
  var of=window.fetch;
  var wf=function(inp,init){
   var p=of.apply(this,arguments);
   try{if(p&&p.then)p.then(function(r){
    try{
     if(!r||!r.ok||r.bodyUsed||r.type==='opaque'||r.type==='opaqueredirect')return;
     var u=r.url||(typeof inp==='string'?inp:(inp&&inp.url||''));
     var ct=String((r.headers&&r.headers.get&&r.headers.get('content-type'))||'').toLowerCase();
     if(ct.indexOf('text/x-component')>=0||/\/_next\/|[_?&]rsc=/i.test(u))return;
     var cl=parseInt((r.headers&&r.headers.get&&r.headers.get('content-length'))||'0',10)||-1;
     if(ct.indexOf('mpegurl')>=0||/\.m3u8(\?|#|$)/i.test(u)){
      report(u,'HLS',-1);
      if(cl<=260000)readRespTextBounded(r,260000,function(t){inspectManifest(u,t);});
     }else if(ct.indexOf('dash+xml')>=0||/\.mpd(\?|#|$)/i.test(u)){
      report(u,'DASH',-1);
      if(cl<=260000)readRespTextBounded(r,260000,function(t){inspectManifest(u,t);});
     }else if(ct.indexOf('video/')===0&&(cl<0||cl>=163840)){
      report(u,ct.indexOf('webm')>=0?'WEBM':'MP4',cl);
     }else if(ct.indexOf('audio/')===0&&(cl<0||cl>=28672)){
      report(u,'AUDIO',cl);
     }else if(u.indexOf('/youtubei/v1/player')>=0&&ct.indexOf('json')>=0){
      r.clone().text().then(function(t){captureYtPlayerJson(u,t);}).catch(function(){});
     }else if(ct.indexOf('json')>=0&&(cl<0||cl<=140000)&&!/googlevideo\.com|youtube\.com|youtu\.be|google-analytics|doubleclick/i.test(u)){
      readRespTextBounded(r,140000,function(t){inspectJsonMedia(u,t);});
     }else{
      var k=kindOf(u);
      if(k)report(u,k,cl);
      else if(shouldSniffBody(u,ct,cl)){
       readRespTextBounded(r,260000,function(t){inspectManifest(u,t);});
      }else if((!ct||ct.indexOf('octet-stream')>=0)&&(cl<0||cl>=163840)&&!isSkippableSniffUrl(u)&&!/googlevideo\.com|\/videoplayback/i.test(u)){
       readRespHeadBytes(r,16,function(b){sniffBinaryMagic(u,b,cl);});
      }
     }
    }catch(e){}
   }).catch(function(){});}catch(e){}
   return p;
  };
  wf.__ax=1;window.fetch=wf;
 }
 if(window.XMLHttpRequest&&XMLHttpRequest.prototype&&!XMLHttpRequest.prototype.open.__ax){
  var oOpen=XMLHttpRequest.prototype.open,oSend=XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open=function(m,u){this.__axU=u?abs(u):'';return oOpen.apply(this,arguments);};
  XMLHttpRequest.prototype.open.__ax=1;
  XMLHttpRequest.prototype.send=function(){
   try{
    var x=this;
    x.addEventListener('load',function(){
     try{
      if(x.status<200||x.status>=300)return;
      var u=x.responseURL||x.__axU||'';
      var ct=String((x.getResponseHeader&&x.getResponseHeader('content-type'))||'').toLowerCase();
      var cl=parseInt((x.getResponseHeader&&x.getResponseHeader('content-length'))||'0',10)||-1;
      var txt=decodeXhrText(x);
      if(ct.indexOf('mpegurl')>=0||/\.m3u8(\?|#|$)/i.test(u)){
       report(u,'HLS',-1);
       if(txt)inspectManifest(u,txt);
      }else if(ct.indexOf('dash+xml')>=0||/\.mpd(\?|#|$)/i.test(u)){
       report(u,'DASH',-1);
       if(txt)inspectManifest(u,txt);
      }else if(ct.indexOf('video/')===0&&(cl<0||cl>65536)){
       report(u,ct.indexOf('webm')>=0?'WEBM':'MP4',cl);
      }else if(ct.indexOf('audio/')===0&&(cl<0||cl>100000)){
       report(u,'AUDIO',cl);
      }else if(u.indexOf('/youtubei/v1/player')>=0&&ct.indexOf('json')>=0&&txt){
       captureYtPlayerJson(u,txt);
      }else if(ct.indexOf('json')>=0&&txt&&txt.length<=140000){
       inspectJsonMedia(u,txt);
      }else if(txt&&txt.length<=520000&&shouldSniffBody(u,ct,cl)){
       inspectManifest(u,txt);
      }else if(x.responseType==='blob'&&x.response&&x.response.size>7&&x.response.size<=520000&&shouldSniffBody(u,ct,x.response.size)){
       try{
        var frB=new FileReader();
        frB.onload=function(){try{if(typeof frB.result==='string')inspectManifest(u,frB.result);}catch(e){}};
        frB.readAsText(x.response);
       }catch(e){}
      }else if(x.responseType==='arraybuffer'&&x.response&&x.response.byteLength>=16&&!isSkippableSniffUrl(u)&&!/googlevideo\.com|\/videoplayback/i.test(u)){
       var abLen=x.response.byteLength;
       var headBytes=new Uint8Array(x.response,0,Math.min(16,abLen));
       if(abLen<=520000&&shouldSniffBody(u,ct,abLen)&&typeof TextDecoder==='function'){
        var isTxtHead=(headBytes[0]===35&&headBytes[1]===69&&headBytes[2]===88&&headBytes[3]===84)||(headBytes[0]===60)||(headBytes[0]===239&&headBytes[1]===187&&headBytes[2]===191);
        if(isTxtHead){
         try{
          var dec=new TextDecoder('utf-8').decode(new Uint8Array(x.response));
          if(inspectManifest(u,dec))return;
         }catch(e){}
        }
       }
       sniffBinaryMagic(u,headBytes,cl>0?cl:abLen);
      }
     }catch(e){}
    });
   }catch(e){}
   return oSend.apply(this,arguments);
  };
 }
 var _lastScanAt=0;
 function scanPlayersDebounced(){var now=Date.now();if(now-_lastScanAt<350)return;_lastScanAt=now;scanPlayers();}
 if(typeof MediaSource!=='undefined'&&MediaSource.prototype&&MediaSource.prototype.addSourceBuffer&&!MediaSource.prototype.addSourceBuffer.__ax){
  var oAsb=MediaSource.prototype.addSourceBuffer;
  MediaSource.prototype.addSourceBuffer=function(){
   __axMseSeen=true;
   return oAsb.apply(this,arguments);
  };
  MediaSource.prototype.addSourceBuffer.__ax=1;
 }
 if(window.URL&&URL.createObjectURL&&!URL.createObjectURL.__ax){
  var oCou=URL.createObjectURL;
  URL.createObjectURL=function(obj){
   try{if(typeof MediaSource!=='undefined'&&obj instanceof MediaSource){__axMseSeen=true;setTimeout(scanPlayersDebounced,180);}}catch(e){}
   return oCou.apply(this,arguments);
  };
  URL.createObjectURL.__ax=1;
 }
 ['loadedmetadata','play','playing'].forEach(function(ev){
  document.addEventListener(ev,function(e){var t=e.target;if(t&&(t.tagName==='VIDEO'||t.tagName==='AUDIO')){scanEl(t);scanPlayersDebounced();}},true);
 });
 var initScan=function(){scanRoot(document,0);scanPlayersDebounced();};
 var schedInitScan=function(){setTimeout(initScan,0);setTimeout(function(){if(Object.keys(seen).length===0)initScan();},1400);};
 if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',schedInitScan,{once:true});}else{schedInitScan();}
 if(B.prewarmHost){
  var _pwHost='';
  document.addEventListener('pointerdown',function(e){
   try{
    var t=e.target;if(!t||!t.closest)return;
    var a=t.closest('a[href]');if(!a||!a.hostname)return;
    var h=a.hostname;
    if(h&&h!==_pwHost&&h!==location.hostname){_pwHost=h;B.prewarmHost(h);}
   }catch(err){}
  },{passive:true,capture:true});
 }
 if(B.setInnerScroll){
  document.addEventListener('touchstart',function(e){
   try{
    if((window.scrollY||document.documentElement.scrollTop||(document.body&&document.body.scrollTop)||0)>2)return;
    var el=e.target;
    while(el&&el!==document&&el!==document.documentElement&&el!==document.body){
     if(el.scrollTop>2&&(el.scrollHeight-el.clientHeight)>4){B.setInnerScroll(true);return;}
     el=el.parentElement;
    }
   }catch(err){}
  },{passive:true,capture:true});
 }
}catch(e){}
})();"""

    const val MEDIA_TRACKER_JS = """(function(){try{
if(window.__axMedia)return;
window.__axBgPlay=true;
window.__axMediaHandlers=window.__axMediaHandlers||{};
try{
 if(navigator.mediaSession&&typeof navigator.mediaSession.setActionHandler==='function'&&!navigator.mediaSession.__axHooked){
  navigator.mediaSession.__axHooked=true;
  var _origSetAH=navigator.mediaSession.setActionHandler.bind(navigator.mediaSession);
  navigator.mediaSession.setActionHandler=function(act,fn){
   try{
    if(act){
     if(typeof fn==='function')window.__axMediaHandlers[String(act)]=fn;
     else delete window.__axMediaHandlers[String(act)];
    }
   }catch(_){}
   return _origSetAH(act,fn);
  };
 }
}catch(_){}
function _isGenericSiteTitle(t){
 try{
  var s=String(t||'').trim().toLowerCase();
  if(!s)return true;
  var h=(location.hostname||'').toLowerCase().replace(/^www\.|^m\./,'');
  if(!h)return false;
  if(s===h||s===(location.hostname||'').toLowerCase())return true;
  var tlds=['com','org','net','io','co','in','app','tv','me','fm','uk','de','fr','jp','kr','br','au','ca','www','m'];
  var parts=h.split('.').filter(function(x){return x&&x.length>1&&tlds.indexOf(x)<0;});
  if(!parts.length)return false;
  var tokens=s.replace(/[^a-z0-9]+/g,' ').trim().split(/\s+/).filter(Boolean);
  if(!tokens.length)return true;
  if(tokens.join('')===parts.join(''))return true;
  for(var i=0;i<tokens.length;i++){
   if(parts.indexOf(tokens[i])<0)return false;
  }
  return true;
 }catch(_){return false;}
}
function _absUrl(u){
 try{
  var s=String(u||'').trim();
  if(!s)return '';
  if(s.indexOf('data:')===0||s.indexOf('blob:')===0)return '';
  return new URL(s,location.href).href;
 }catch(_){return '';}
}
function _isSiteIconUrl(u){
 var lu=String(u||'').toLowerCase();
 return lu.indexOf('favicon')>=0||lu.indexOf('logo')>=0||lu.indexOf('sprite')>=0||lu.indexOf('/icons/')>=0||lu.indexOf('apple-touch-icon')>=0||lu.indexOf('manifest')>=0||lu.indexOf('icon_')>=0;
}
function _extractArt(artList){
 try{
  if(!artList||!artList.length)return '';
  var bestW=-1,bestSrc='';
  for(var ai=0;ai<artList.length;ai++){
   var it=artList[ai];
   if(!it||!it.src)continue;
   var resolved=_absUrl(it.src);
   if(!resolved||_isSiteIconUrl(resolved))continue;
   var sz=String(it.sizes||'');
   var w=parseInt(sz.split('x')[0],10)||0;
   if(w>=bestW){bestW=w;bestSrc=resolved;}
  }
  return bestSrc;
 }catch(_){return '';}
}
function _fallbackArt(m){
 try{
  if(m&&m.poster){var ps=_absUrl(m.poster);if(ps)return ps;}
  if(m&&m.getBoundingClientRect&&document.elementFromPoint){
   var rc=m.getBoundingClientRect();
   if(rc.width>=40&&rc.height>=40){
    var cx=rc.left+rc.width*0.5,cy=rc.top+rc.height*0.5;
    if(cx>=0&&cy>=0&&cx<window.innerWidth&&cy<window.innerHeight){
     var hit=document.elementFromPoint(cx,cy);
     var img=hit?(hit.tagName==='IMG'?hit:(hit.querySelector?hit.querySelector('img'):null)):null;
     if(img&&(img.naturalWidth||0)>=100&&(img.naturalHeight||0)>=100){
      var isrc=_absUrl(img.currentSrc||img.src);
      if(isrc)return isrc;
     }
    }
   }
  }
  var imgs=document.querySelectorAll('img');
  var bestArea=0,bestUrl='';
  for(var ii=0;ii<imgs.length&&ii<40;ii++){
   var im=imgs[ii];
   var nw=im.naturalWidth||0,nh=im.naturalHeight||0;
   if(nw<160||nh<160)continue;
   var ratio=nw/nh;
   if(ratio<0.75||ratio>1.35)continue;
   var irc=im.getBoundingClientRect();
   if(irc.width<110||irc.height<110)continue;
   var u=_absUrl(im.currentSrc||im.src);
   if(!u)continue;
   var lu=u.toLowerCase();
   if(lu.indexOf('logo')>=0||lu.indexOf('favicon')>=0||lu.indexOf('sprite')>=0)continue;
   var area=irc.width*irc.height;
   if(area>bestArea){bestArea=area;bestUrl=u;}
  }
  if(bestUrl)return bestUrl;
 }catch(_){}
 return '';
}
function _captureMeta(mObj){
 try{
  if(!mObj)return;
  var t=mObj.title?String(mObj.title).trim():'';
  var a=mObj.artist?String(mObj.artist).trim():(mObj.album?String(mObj.album).trim():'');
  var u=_extractArt(mObj.artwork);
  if(!t&&!a&&!u)return;
  var isGen=!t||(_isGenericSiteTitle(t)&&!a);
  var prev=window.__axCapturedMeta;
  var prevReal=prev&&prev.title&&(!_isGenericSiteTitle(prev.title)||prev.artist);
  if(isGen&&prevReal)return;
  var changed=!prev||prev.title!==t||prev.artist!==a||prev.artUrl!==u;
  window.__axCapturedMeta={title:t,artist:a,artUrl:u,at:Date.now()};
  if(changed){setTimeout(function(){try{report(true);}catch(_){}},40);}
 }catch(_){}
}
try{
 if(typeof window.MediaMetadata==='function'&&!window.__axMetaCtorHooked){
  window.__axMetaCtorHooked=true;
  var _OrigMM=window.MediaMetadata;
  window.MediaMetadata=function(init){
   _captureMeta(init);
   return new _OrigMM(init);
  };
  window.MediaMetadata.prototype=_OrigMM.prototype;
 }
}catch(_){}
try{
 if(navigator.mediaSession&&!navigator.mediaSession.__axMetaPropHooked){
  var _msProto=Object.getPrototypeOf(navigator.mediaSession);
  var _mdDesc=_msProto?Object.getOwnPropertyDescriptor(_msProto,'metadata'):null;
  if(_mdDesc&&_mdDesc.configurable&&typeof _mdDesc.set==='function'){
   navigator.mediaSession.__axMetaPropHooked=true;
   Object.defineProperty(_msProto,'metadata',{
    configurable:true,
    enumerable:true,
    get:function(){return _mdDesc.get?_mdDesc.get.call(this):null;},
    set:function(v){
     _captureMeta(v);
     return _mdDesc.set.call(this,v);
    }
   });
  }
 }
}catch(_){}
try{
 var _hd=Object.getOwnPropertyDescriptor(Document.prototype,'hidden');
 var _vs=Object.getOwnPropertyDescriptor(Document.prototype,'visibilityState');
 Object.defineProperty(document,'hidden',{get:function(){return window.__axBgPlay?false:(_hd&&_hd.get?_hd.get.call(document):false);},configurable:true});
 Object.defineProperty(document,'webkitHidden',{get:function(){return window.__axBgPlay?false:(_hd&&_hd.get?_hd.get.call(document):false);},configurable:true});
 Object.defineProperty(document,'visibilityState',{get:function(){return window.__axBgPlay?'visible':(_vs&&_vs.get?_vs.get.call(document):'visible');},configurable:true});
 Object.defineProperty(document,'webkitVisibilityState',{get:function(){return window.__axBgPlay?'visible':(_vs&&_vs.get?_vs.get.call(document):'visible');},configurable:true});
 var _blkVis=function(e){if(window.__axBgPlay){try{e.stopImmediatePropagation();}catch(_){}}};
 document.addEventListener('visibilitychange',_blkVis,true);
 document.addEventListener('webkitvisibilitychange',_blkVis,true);
 window.addEventListener('visibilitychange',_blkVis,true);
 document.addEventListener('freeze',_blkVis,true);
 var _lastUserAct=0;
 var _markUser=function(){_lastUserAct=Date.now();};
 var _isUserGesture=function(){try{return ((Date.now()-_lastUserAct)<5500)||Boolean(navigator.userActivation&&navigator.userActivation.isActive);}catch(_){return (Date.now()-_lastUserAct)<5500;}};
 var _isAutoplayBlocked=function(){try{if(window.__axBlockAutoplay)return true;var B=window.AurexFlutterPlayer;return Boolean(B&&B.isAutoplayBlocked&&B.isAutoplayBlocked());}catch(_){return !!window.__axBlockAutoplay;}};
 var _isFgAudibleVideo=function(m){try{return Boolean(m&&m.tagName==='VIDEO'&&!m.muted&&m.volume>=0.01&&(!document.hasFocus||document.hasFocus())&&_isVideoVisiblyRendered(m));}catch(_){return false;}};
 window.addEventListener('pointerdown',_markUser,true);
 window.addEventListener('pointerup',_markUser,true);
 window.addEventListener('touchstart',_markUser,true);
 window.addEventListener('touchend',_markUser,true);
 window.addEventListener('click',_markUser,true);
 window.addEventListener('keydown',_markUser,true);
 document.addEventListener('play',function(e){
  var m=e&&e.target;if(!m||(m.tagName!=='VIDEO'&&m.tagName!=='AUDIO'))return;
  var ug=_isUserGesture();
  if(!ug&&!window.__aurexExplicitUserPlay&&window.__aurexExplicitPauseUntil&&Date.now()<window.__aurexExplicitPauseUntil){
   try{m.pause();}catch(_){}
   return;
  }
  if(_isAutoplayBlocked()&&!ug&&!m.__axUserEngaged&&!_isFgAudibleVideo(m)){
   try{m.pause();}catch(_){}
   return;
  }
  if(ug){m.__axUserEngaged=true;m.__axUserInitiated=true;window.__aurexExplicitPauseUntil=0;}
  window.__aurexExplicitUserPause=false;m.__axWasPlaying=Date.now();
 },true);
 document.addEventListener('pause',function(e){
  var m=e&&e.target;if(!m||(m.tagName!=='VIDEO'&&m.tagName!=='AUDIO'))return;
  var realHid=_hd&&_hd.get?_hd.get.call(document):false;
  var userTapped=(Date.now()-_lastUserAct)<1800;
  if(userTapped||(!realHid&&document.hasFocus&&document.hasFocus())){
   window.__aurexExplicitUserPause=true;
   window.__aurexBgWasPlaying=false;
   return;
  }
  if(!window.__axBgPlay||window.__aurexExplicitUserPause)return;
  if(m.ended||!m.__axWasPlaying)return;
  var retry=function(){try{if(window.__axBgPlay&&!window.__aurexExplicitUserPause&&window.__aurexBgWasPlaying!==false&&m.paused&&!m.ended&&(Date.now()-_lastUserAct)>=1800){var p=m.play();if(p&&p.catch)p.catch(function(){});}}catch(_){}};
  setTimeout(retry,180);setTimeout(retry,650);
 },true);
}catch(e){}
function isYtBrowseFeedPage(){
 try{
  if(window.__axIsYtBrowseFeed)return !!window.__axIsYtBrowseFeed();
  var h=(location.hostname||'').toLowerCase();
  if(h==='music.youtube.com')return false;
  if(h!=='youtube.com'&&h!=='m.youtube.com'&&h!=='www.youtube.com'&&!h.endsWith('.youtube.com'))return false;
  var p=(location.pathname||'/').toLowerCase();
  return !(p.indexOf('/watch')===0||p.indexOf('/shorts')===0||p.indexOf('/live')===0||p.indexOf('/embed')===0||p.indexOf('/clip')===0);
 }catch(e){return false;}
}
var __pool=window.__axMediaPool||(window.__axMediaPool=[]);
if(!window.__axMediaPlayHooked){
 window.__axMediaPlayHooked=1;
 try{
  var _oPlay=HTMLMediaElement.prototype.play;
  HTMLMediaElement.prototype.play=function(){
   try{
    var _ug=_isUserGesture();
    if(!_ug&&!window.__aurexExplicitUserPlay&&window.__aurexExplicitPauseUntil&&Date.now()<window.__aurexExplicitPauseUntil){
     try{this.pause();}catch(_){}
     return Promise.resolve();
    }
    if(_isAutoplayBlocked()&&!_ug&&!this.__axUserEngaged&&!_isFgAudibleVideo(this)){
     try{this.pause();}catch(_){}
     return Promise.resolve();
    }
    if(_ug){this.__axUserEngaged=true;this.__axUserInitiated=true;window.__aurexExplicitPauseUntil=0;}
    if(__pool.indexOf(this)<0){
     __pool.push(this);
     if(__pool.length>12)__pool.shift();
     var self=this;
     ['play','playing','pause','ended','loadedmetadata','durationchange'].forEach(function(ev){self.addEventListener(ev,function(){report(true);},false);});
    }
    report(true);
   }catch(e){}
   return _oPlay.apply(this,arguments);
  };
 }catch(e){}
}
function _bgAlpha(bg){
 if(!bg||bg==='transparent'||bg==='none')return 0;
 var m=bg.match(/rgba?\(\s*\d+\s*,\s*\d+\s*,\s*\d+(?:\s*,\s*([\d.]+))?\s*\)/i);
 if(!m)return 0;
 return m[1]===undefined?1:parseFloat(m[1]);
}
function _isVideoVisiblyRendered(m){
 try{
  if(!m||m.tagName!=='VIDEO')return false;
  if((m.videoWidth||0)<160||(m.videoHeight||0)<90)return false;
  if(!m.isConnected)return false;
  var el=m,steps=0;
  while(el&&el.nodeType===1&&steps<12){
   steps++;
   var cs=getComputedStyle(el);
   if(cs&&(cs.display==='none'||cs.visibility==='hidden'||parseFloat(cs.opacity||'1')<0.08))return false;
   el=el.parentElement;
  }
  var rc=m.getBoundingClientRect();
  if(rc.width<120||rc.height<68)return false;
  var vw=window.innerWidth||0,vh=window.innerHeight||0;
  if(vw<=0||vh<=0)return false;
  var visW=Math.min(rc.right,vw)-Math.max(rc.left,0);
  var visH=Math.min(rc.bottom,vh)-Math.max(rc.top,0);
  if(visW<80||visH<50)return false;
  // Generic occlusion check: if an opaque <img> (cover art) or opaque page overlay/sheet covers the video center, treat as audio-only
  var cx=Math.max(0,rc.left)+visW*0.5,cy=Math.max(0,rc.top)+visH*0.5;
  if(cx>=0&&cy>=0&&cx<vw&&cy<vh&&document.elementFromPoint){
   var hit=document.elementFromPoint(cx,cy);
   if(hit&&hit!==m&&!(m.contains&&m.contains(hit))){
    var img=hit.tagName==='IMG'?hit:(hit.querySelector?hit.querySelector('img'):null);
    if(img&&(img.naturalWidth||0)>0){
     var ics=getComputedStyle(img),irc=img.getBoundingClientRect();
     if(ics&&ics.display!=='none'&&ics.visibility!=='hidden'&&parseFloat(ics.opacity||'1')>0.85&&irc.width>=rc.width*0.55&&irc.height>=rc.height*0.55)return false;
    }
    var cur=hit,hSteps=0;
    while(cur&&cur.nodeType===1&&cur!==document.body&&cur!==document.documentElement&&hSteps<10){
     hSteps++;
     if(cur===m||(cur.contains&&cur.contains(m)))break;
     var hcs=getComputedStyle(cur),hrc=cur.getBoundingClientRect();
     if(hcs&&hcs.display!=='none'&&hcs.visibility!=='hidden'&&parseFloat(hcs.opacity||'1')>0.85&&_bgAlpha(hcs.backgroundColor)>=0.85&&hrc.width>=rc.width*0.55&&hrc.height>=rc.height*0.55)return false;
     cur=cur.parentElement;
    }
   }
  }
  return true;
 }catch(e){return false;}
}
function pickMedia(){
 if(isYtBrowseFeedPage())return null;
 var vs=Array.from(document.querySelectorAll('video,audio'));
 for(var pi=0;pi<__pool.length;pi++){var pm=__pool[pi];if(pm&&vs.indexOf(pm)<0)vs.push(pm);}
 var best=null,bestScore=-1;
 for(var i=0;i<vs.length;i++){
  var m=vs[i];
  if(!m)continue;
  var silent=(m.muted||m.volume<0.01);
  var playingNow=!m.paused&&!m.ended&&m.readyState>=2;
  if(m.tagName==='VIDEO'){
   var isRealPip=window.__axIsRealPipVideo?!!window.__axIsRealPipVideo(m):true;
   if(!isRealPip){
    // Never drop actively playing audible media (hidden/small audio-backed video or cover-art occluded players)
    var longEnough=(!isFinite(m.duration)||m.duration<=0||m.duration>=5.0);
    var allowFallback=!silent&&((playingNow&&longEnough)||(m.__axUserEngaged&&longEnough));
    if(!allowFallback)continue;
   }else if(!window.__axIsRealPipVideo){
    if(silent&&!m.__axUserEngaged)continue;
    if((m.muted&&!m.controls&&(m.loop||m.autoplay))||(window.__axIsDecoMedia&&window.__axIsDecoMedia(m)))continue;
   }
  }else{
   if(window.__axIsRelevantAudio){
    if(!window.__axIsRelevantAudio(m)&&!(playingNow&&!silent&&(!isFinite(m.duration)||m.duration<=0||m.duration>=5.0)))continue;
   }else if(silent||(isFinite(m.duration)&&m.duration>0&&m.duration<5.0&&!m.__axUserEngaged))continue;
  }
  var sc=0;
  if(!m.paused&&!m.ended)sc+=100;
  if(!silent)sc+=70;
  if(m.__axUserEngaged)sc+=35;
  if(m.tagName==='VIDEO'&&(m.videoWidth||0)>=120&&(m.videoHeight||0)>=90)sc+=40;
  if(isFinite(m.duration)&&m.duration>=10)sc+=20;
  if(sc>bestScore){bestScore=sc;best=m;}
 }
 return best;
}
var _lastSig='';
function report(force){
 try{
  var m=pickMedia();
  var B=window.AurexFlutterPlayer;
  if(!B||!B.onState)return;
  if(!m){if(!force&&_lastSig==='0')return;_lastSig='0';B.onState(false,false,0,0,1,'',false,'','');return;}
  var playing=!m.paused&&!m.ended&&m.readyState>=2;
  var hasVid=_isVideoVisiblyRendered(m);
  var ct=isFinite(m.currentTime)?m.currentTime:0;
  var dur=isFinite(m.duration)?m.duration:0;
  var rate=isFinite(m.playbackRate)?m.playbackRate:1;
  var ttl='',art='',artUrl='';
  var _src=String(m.currentSrc||m.src||'');
  var _prevSrc=window.__axLastSrc||'';
  var _prevDur=typeof window.__axLastDur==='number'?window.__axLastDur:0;
  var _prevCt=typeof window.__axLastCt==='number'?window.__axLastCt:0;
  var _trackChanged=false;
  if(_prevSrc&&_src&&_src!==_prevSrc&&_src.indexOf('blob:')!==0&&_prevSrc.indexOf('blob:')!==0)_trackChanged=true;
  if(_prevDur>0&&dur>0&&Math.abs(dur-_prevDur)>2.0)_trackChanged=true;
  if(_prevCt>=5.0&&ct<2.5)_trackChanged=true;
  if(_src)window.__axLastSrc=_src;
  if(dur>0)window.__axLastDur=dur;
  window.__axLastCt=ct;
  if(_trackChanged){
   window.__axMetaTitle='';window.__axMetaArtist='';window.__axMetaArt='';
   var _cm0=window.__axCapturedMeta;
   if(_cm0&&(Date.now()-(_cm0.at||0))>2500)window.__axCapturedMeta=null;
   setTimeout(function(){try{report(true);}catch(_){}},300);
   setTimeout(function(){try{report(true);}catch(_){}},950);
  }
  var _liveTtl='',_liveArt='',_liveArtUrl='';
  try{
   var md=navigator.mediaSession&&navigator.mediaSession.metadata;
   if(md){
    if(md.title)_liveTtl=String(md.title).trim();
    if(md.artist)_liveArt=String(md.artist).trim();
    else if(md.album)_liveArt=String(md.album).trim();
    _liveArtUrl=_extractArt(md.artwork);
   }
  }catch(e){}
  var _cm=window.__axCapturedMeta;
  var _liveGeneric=!_liveTtl||(_isGenericSiteTitle(_liveTtl)&&!_liveArt);
  if(_liveGeneric&&_cm&&_cm.title&&(!_isGenericSiteTitle(_cm.title)||_cm.artist)){
   _liveTtl=_cm.title;
   if(!_liveArt&&_cm.artist)_liveArt=_cm.artist;
   if(!_liveArtUrl&&_cm.artUrl)_liveArtUrl=_cm.artUrl;
   _liveGeneric=false;
  }else if(!_liveGeneric&&_cm&&_cm.title===_liveTtl){
   if(!_liveArt&&_cm.artist)_liveArt=_cm.artist;
   if(!_liveArtUrl&&_cm.artUrl)_liveArtUrl=_cm.artUrl;
  }
  var _cachedTtl=window.__axMetaTitle||'';
  var _cachedReal=_cachedTtl&&!_isGenericSiteTitle(_cachedTtl);
  if(!_liveGeneric){
   if(_cachedReal&&_liveTtl!==_cachedTtl){
    window.__axMetaArtist='';window.__axMetaArt='';
   }
   ttl=_liveTtl;window.__axMetaTitle=ttl;
   if(_liveArt){art=_liveArt;window.__axMetaArtist=art;}
   if(_liveArtUrl){artUrl=_liveArtUrl;window.__axMetaArt=artUrl;}
  }else if(_cachedReal){
   ttl=_cachedTtl;
   art=window.__axMetaArtist||'';
   artUrl=window.__axMetaArt||'';
  }else{
   ttl=_liveTtl||_cachedTtl;
   art=_liveArt||window.__axMetaArtist||'';
   artUrl=_liveArtUrl||window.__axMetaArt||'';
  }
  if(!art&&window.__axMetaArtist)art=window.__axMetaArtist;
  if(!artUrl&&window.__axMetaArt)artUrl=window.__axMetaArt;
  if(!ttl)ttl=document.title||'';
  if(!artUrl&&ttl&&!_isGenericSiteTitle(ttl)){var _fa=_fallbackArt(m);if(_fa){artUrl=_fa;}}
  var _ui=Boolean(m.__axUserInitiated||m.__axUserEngaged||_isUserGesture());
  var sig=(playing?1:0)+'|'+(hasVid?1:0)+'|'+Math.floor(ct)+'|'+Math.floor(dur)+'|'+rate+'|'+ttl+'|'+art+'|'+artUrl+'|'+(_ui?1:0);
  if(!force&&sig===_lastSig)return;_lastSig=sig;
  _lastMedia=m;
  B.onState(playing,hasVid,ct,dur,rate,ttl,_ui,art,artUrl);
 }catch(e){}
}
var _lastMedia=null;
function _targetMedia(){
 var m=pickMedia();
 if(m)return m;
 if(_lastMedia&&(_lastMedia.isConnected||_lastMedia.readyState>=1))return _lastMedia;
 return document.querySelector('video,audio');
}
function _clickBtn(sel){
 try{var b=document.querySelector(sel);if(b){b.click();return true;}}catch(e){}
 return false;
}
function _setPlayingState(wantPlay){
 try{
  window.__aurexBgTransitionUntil=0;
  window.__aurexExplicitUserPause=!wantPlay;
  window.__aurexExplicitUserPlay=!!wantPlay;
  window.__aurexExplicitPauseUntil=wantPlay?0:(Date.now()+1400);
  if(wantPlay){setTimeout(function(){window.__aurexExplicitUserPlay=false;},700);}
  var m=_targetMedia();
  var mp=document.getElementById('movie_player');
  var hs=window.__axMediaHandlers||{};
  if(wantPlay){
   if(m){m.__axUserEngaged=true;m.__axUserInitiated=true;}
   if(mp&&typeof mp.playVideo==='function'){try{mp.playVideo();}catch(e){}}
   if(m){try{var p=m.play();if(p&&p.catch)p.catch(function(){});}catch(e){}}
   if(window.__lqPip&&window.__lqPip.setPlay&&m&&m.tagName==='VIDEO'){try{window.__lqPip.setPlay(true);}catch(_){}}
   else if(typeof hs.play==='function'){try{hs.play({action:'play'});}catch(_){}}
   report(true);
   setTimeout(function(){
    if(window.__aurexExplicitUserPause)return;
    var cur=_targetMedia();
    if(cur&&cur.paused&&!cur.ended){
     if(typeof hs.play==='function'){try{hs.play({action:'play'});}catch(_){}}
     try{var p2=cur.play();if(p2&&p2.catch)p2.catch(function(){});}catch(_){}
     if(cur.paused){_clickBtn('[aria-label*="Play" i]:not([aria-label*="Playlist" i]),button[data-testid="control-button-playpause"][aria-label*="Play" i]');}
     report(true);
    }
   },220);
  }else{
   if(window.__lqPip&&window.__lqPip.setPlay&&m&&m.tagName==='VIDEO'){try{window.__lqPip.setPlay(false);}catch(_){}}
   if(mp&&typeof mp.pauseVideo==='function'){try{mp.pauseVideo();}catch(e){}}
   if(typeof hs.pause==='function'){try{hs.pause({action:'pause'});}catch(_){}}
   var all=document.querySelectorAll('video,audio');
   for(var i=0;i<all.length;i++){try{if(all[i]&&!all[i].paused)all[i].pause();}catch(e){}}
   for(var pi=0;pi<__pool.length;pi++){try{if(__pool[pi]&&!__pool[pi].paused)__pool[pi].pause();}catch(e){}}
   if(m&&!m.paused){try{m.pause();}catch(e){}}
   report(true);
   setTimeout(function(){
    if(!window.__aurexExplicitUserPause)return;
    var all2=document.querySelectorAll('video,audio');
    for(var j=0;j<all2.length;j++){try{if(all2[j]&&!all2[j].paused)all2[j].pause();}catch(_){}}
    for(var pj=0;pj<__pool.length;pj++){try{if(__pool[pj]&&!__pool[pj].paused)__pool[pj].pause();}catch(_){}}
    var mp2=document.getElementById('movie_player');
    if(mp2&&typeof mp2.pauseVideo==='function'){try{mp2.pauseVideo();}catch(_){}}
    report(true);
   },180);
  }
 }catch(e){}
}
window.__axMedia={
 toggle:function(){
  var m=_targetMedia();
  var isNow=m?!m.paused&&!m.ended:false;
  if(!m&&window.__lqPip&&window.__lqPip.toggleAudio){window.__lqPip.toggleAudio();setTimeout(function(){report(true);},120);return;}
  _setPlayingState(!isNow);
 },
 play:function(){_setPlayingState(true);},
 pause:function(){_setPlayingState(false);},
 next:function(){
  try{
   var h=window.__axMediaHandlers&&window.__axMediaHandlers.nexttrack;
   if(typeof h==='function'){try{h({action:'nexttrack'});setTimeout(function(){report(true);},280);return;}catch(_){}}
   if(_clickBtn('button.next-button,[aria-label*="Next" i]:not([aria-label*="Play next" i]),[role="button"][aria-label*="Next" i]:not([aria-label*="Play next" i]),[data-testid="control-button-skip-forward"],.ytp-next-button')){setTimeout(function(){report(true);},280);return;}
   var mp=document.getElementById('movie_player');
   if(mp&&typeof mp.nextVideo==='function'){mp.nextVideo();setTimeout(function(){report(true);},280);return;}
   if(window.__lqPip&&window.__lqPip.nextTrack&&window.__lqPip.nextTrack()){setTimeout(function(){report(true);},280);return;}
  }catch(e){}
 },
 prev:function(){
  try{
   var h=window.__axMediaHandlers&&window.__axMediaHandlers.previoustrack;
   if(typeof h==='function'){try{h({action:'previoustrack'});setTimeout(function(){report(true);},280);return;}catch(_){}}
   if(_clickBtn('button.previous-button,[aria-label*="Previous" i],[role="button"][aria-label*="Previous" i],[data-testid="control-button-skip-back"],.ytp-prev-button')){setTimeout(function(){report(true);},280);return;}
   var mp=document.getElementById('movie_player');
   if(mp&&typeof mp.previousVideo==='function'){mp.previousVideo();setTimeout(function(){report(true);},280);return;}
   if(window.__lqPip&&window.__lqPip.prevTrack&&window.__lqPip.prevTrack()){setTimeout(function(){report(true);},280);return;}
   var m=_targetMedia();if(m&&isFinite(m.currentTime)){m.currentTime=0;report(true);}
  }catch(e){}
 },
 seekBy:function(sec){var m=_targetMedia();if(m&&isFinite(m.currentTime)){m.currentTime=Math.max(0,m.currentTime+(Number(sec)||0));report(true);}},
 seekTo:function(sec){var s=Math.max(0,Number(sec)||0);try{var h=window.__axMediaHandlers&&window.__axMediaHandlers.seekto;if(typeof h==='function'){h({action:'seekto',seekTime:s,fastSeek:false});}}catch(_){}var m=_targetMedia();if(m&&isFinite(s)&&Math.abs((m.currentTime||0)-s)>1.2){try{m.currentTime=s;}catch(_){}}setTimeout(function(){report(true);},80);},
 setRate:function(r){var m=_targetMedia();if(m){m.playbackRate=Math.max(0.5,Math.min(2.5,Number(r)||1));report(true);}}
};
var _tm=0;
function syncTimer(){
 var m=pickMedia();
 var active=Boolean(m&&!m.paused&&!m.ended);
 if(active&&!_tm){_tm=setInterval(function(){var cur=pickMedia();if(!cur||(cur.tagName==='VIDEO'&&!cur.isConnected)||cur.paused||cur.ended){clearInterval(_tm);_tm=0;report(true);return;}report(false);},1200);}
 else if(!active&&_tm){clearInterval(_tm);_tm=0;}
}
['play','playing','pause','ended','ratechange','volumechange','loadedmetadata'].forEach(function(ev){
 document.addEventListener(ev,function(e){var t=e.target;if(t&&(t.tagName==='VIDEO'||t.tagName==='AUDIO')){if(__pool.indexOf(t)<0){__pool.push(t);if(__pool.length>16)__pool.shift();}report();syncTimer();}},true);
});
}catch(e){}})();"""

    const val READER_MODE_JS = """(function(){try{
var ex=document.getElementById('__axReaderRoot');
if(ex){ex.remove();var sb=document.getElementById('__axReaderBar');if(sb)sb.remove();var pb=document.getElementById('__axReaderProg');if(pb)pb.remove();var st0=document.getElementById('__axReaderSt');if(st0)st0.remove();return 'exit';}
var art=document.querySelector('article')||document.querySelector('main,[role="main"]')||document.body;
var ps=Array.from(art.querySelectorAll('p,h1,h2,h3,blockquote,li')).filter(function(e){return (e.innerText||'').trim().length>26;});
if(ps.length<2)return 'none';
var pref={theme:'oled',font:'serif',size:19};
try{var sv=JSON.parse(localStorage.getItem('__axRdPref')||'{}');if(sv.theme)pref.theme=sv.theme;if(sv.font)pref.font=sv.font;if(sv.size)pref.size=Math.max(15,Math.min(27,sv.size|0));}catch(e){}
function saveP(){try{localStorage.setItem('__axRdPref',JSON.stringify(pref));}catch(e){}}
var TH={oled:{bg:'#000000',fg:'#f2f2f7',sub:'#98989f',card:'#15151a'},dark:{bg:'#12151f',fg:'#eef2fc',sub:'#9aa3b8',card:'#1d2233'},sepia:{bg:'#f5eedc',fg:'#3a2e22',sub:'#7a6754',card:'#e8ddc4'},light:{bg:'#ffffff',fg:'#1a1c20',sub:'#636874',card:'#eef1f6'}};
var FN={serif:'Georgia,"Times New Roman",serif',sans:'-apple-system,BlinkMacSystemFont,Roboto,sans-serif',mono:'ui-monospace,Menlo,Consolas,monospace'};
var ov=document.createElement('div');ov.id='__axReaderRoot';
ov.style.cssText='position:fixed;inset:0;z-index:2147483645;overflow-y:auto;padding:56px 20px 120px;-webkit-overflow-scrolling:touch;';
var prog=document.createElement('div');prog.id='__axReaderProg';
prog.style.cssText='position:fixed;top:0;left:0;right:0;height:3px;z-index:2147483647;background:rgba(128,128,128,0.18);';
var pFill=document.createElement('div');pFill.style.cssText='height:100%;width:0%;background:#0A84FF;transition:width 80ms linear;';
prog.appendChild(pFill);
var bar=document.createElement('div');bar.id='__axReaderBar';
bar.style.cssText='position:fixed;top:10px;left:12px;right:12px;z-index:2147483647;display:flex;align-items:center;gap:6px;padding:6px 10px;border-radius:999px;backdrop-filter:blur(16px);-webkit-backdrop-filter:blur(16px);border:1px solid rgba(128,128,128,0.22);font:600 12px -apple-system,sans-serif;';
function mkBtn(txt,fn){var b=document.createElement('button');b.textContent=txt;b.style.cssText='border:0;border-radius:999px;padding:5px 9px;background:rgba(128,128,128,0.18);color:inherit;font:inherit;cursor:pointer;';b.onclick=fn;return b;}
var inner=document.createElement('div');inner.style.cssText='max-width:680px;margin:0 auto;';
var h=document.createElement('h1');h.textContent=document.title||'Article';h.style.cssText='font-size:1.45em;line-height:1.28;margin:0 0 8px;';inner.appendChild(h);
var meta=document.createElement('div');meta.style.cssText='font-size:0.74em;margin:0 0 22px;opacity:0.7;';inner.appendChild(meta);
var words=0;
ps.slice(0,220).forEach(function(n){var t=(n.innerText||'').trim();words+=t.split(/\s+/).length;var el=document.createElement(n.tagName==='H2'||n.tagName==='H3'?'h2':'p');el.textContent=t;el.style.cssText=n.tagName==='H2'||n.tagName==='H3'?'font-size:1.15em;margin:22px 0 10px;':'margin:0 0 15px;';inner.appendChild(el);});
var mins=Math.max(1,Math.round(words/210));
meta.textContent=mins+' min read \u00B7 '+words+' words \u00B7 '+location.hostname.replace(/^www\./,'');
ov.appendChild(inner);
function applyStyle(){
 var t=TH[pref.theme]||TH.oled;
 ov.style.background=t.bg;ov.style.color=t.fg;ov.style.fontFamily=FN[pref.font]||FN.serif;ov.style.fontSize=pref.size+'px';ov.style.lineHeight='1.72';
 bar.style.background=t.card;bar.style.color=t.fg;
 saveP();
}
bar.appendChild(mkBtn('A-',function(){pref.size=Math.max(15,pref.size-2);applyStyle();}));
bar.appendChild(mkBtn('A+',function(){pref.size=Math.min(27,pref.size+2);applyStyle();}));
bar.appendChild(mkBtn('Font',function(){pref.font=pref.font==='serif'?'sans':(pref.font==='sans'?'mono':'serif');applyStyle();}));
bar.appendChild(mkBtn('Theme',function(){var ord=['oled','dark','sepia','light'];pref.theme=ord[(ord.indexOf(pref.theme)+1)%ord.length];applyStyle();}));
var sp=document.createElement('div');sp.style.flex='1';bar.appendChild(sp);
bar.appendChild(mkBtn('Done',function(){ov.remove();bar.remove();prog.remove();}));
ov.addEventListener('scroll',function(){var d=ov.scrollHeight-ov.clientHeight;pFill.style.width=(d>0?Math.min(100,(ov.scrollTop/d)*100):100)+'%';},{passive:true});
applyStyle();
document.body.appendChild(ov);document.body.appendChild(prog);document.body.appendChild(bar);
return 'ok:'+mins;
}catch(e){return 'none';}})();"""

    const val EXTRACT_ARTICLE_TEXT_JS = """(function(){try{
var root=document.getElementById('__axReaderRoot')||document.querySelector('article')||document.querySelector('main,[role="main"]')||document.body;
if(!root)return '';
var ps=Array.from(root.querySelectorAll('h1,h2,h3,p,blockquote,li')).map(function(e){return (e.innerText||'').trim();}).filter(function(t){return t.length>20;});
return ps.slice(0,180).join('. ').slice(0,18000);
}catch(e){return '';}})();"""
}
