import 'dart:async';
import 'dart:collection';
import 'dart:io';
import 'dart:typed_data';
import 'package:path_provider/path_provider.dart';
import '../download_manager.dart';
import '../engines/aurex_http.dart';
import '../engines/json_isolate.dart';
import '../native_bridge.dart';

class PageImageItem {
  final String url;
  final String thumbUrl;
  final int width;
  final int height;
  final String alt;
  final String format;
  final String source;
  final String referer;
  final String ua;
  final String cookie;

  const PageImageItem({
    required this.url,
    this.thumbUrl = '',
    this.width = 0,
    this.height = 0,
    this.alt = '',
    this.format = 'JPG',
    this.source = 'img',
    this.referer = '',
    this.ua = '',
    this.cookie = '',
  });

  String get previewUrl => thumbUrl.isNotEmpty ? thumbUrl : url;
  int get pixelArea => width * height;
  String get resolutionLabel => (width > 0 && height > 0) ? '${width}×$height' : format;

  String get mimeType => switch (format.toUpperCase()) {
        'PNG' => 'image/png',
        'WEBP' => 'image/webp',
        'AVIF' => 'image/avif',
        'GIF' => 'image/gif',
        'SVG' => 'image/svg+xml',
        _ => 'image/jpeg',
      };

  String get fileExt => switch (format.toUpperCase()) {
        'PNG' => 'png',
        'WEBP' => 'webp',
        'AVIF' => 'avif',
        'GIF' => 'gif',
        'SVG' => 'svg',
        _ => 'jpg',
      };
}

class AurexImageCache {
  static final AurexImageCache instance = AurexImageCache._();
  AurexImageCache._();

  static const int _maxRamEntries = 80;
  static const int _maxRamBytes = 12 * 1024 * 1024;
  static const int _maxDiskBytes = 32 * 1024 * 1024;
  static const int _maxSingleImageBytes = 6 * 1024 * 1024;
  static const int _diskTtlMs = 7 * 24 * 3600 * 1000;

  final LinkedHashMap<String, Uint8List> _ram = LinkedHashMap<String, Uint8List>();
  final Map<String, Future<Uint8List?>> _inFlight = <String, Future<Uint8List?>>{};
  int _ramBytes = 0;
  Directory? _diskDir;
  bool _diskPrunedThisSession = false;

  String _hashKey(String url) {
    var h1 = 0x811c9dc5;
    var h2 = 0x01000193;
    for (var i = 0; i < url.length; i++) {
      final c = url.codeUnitAt(i);
      h1 ^= c;
      h1 = (h1 * 0x01000193) & 0xFFFFFFFF;
      h2 ^= (c + i);
      h2 = (h2 * 0x811c9dc5) & 0xFFFFFFFF;
    }
    return '${h1.toRadixString(16).padLeft(8, '0')}${h2.toRadixString(16).padLeft(8, '0')}';
  }

  Future<Directory?> _ensureDiskDir() async {
    if (_diskDir != null) return _diskDir;
    try {
      final tmp = await getTemporaryDirectory();
      final d = Directory('${tmp.path}/ax_img_cache');
      if (!await d.exists()) await d.create(recursive: true);
      _diskDir = d;
      if (!_diskPrunedThisSession) {
        _diskPrunedThisSession = true;
        unawaited(_pruneDiskIfNeeded());
      }
      return d;
    } catch (_) {
      return null;
    }
  }

  Uint8List? peekRam(String url) {
    final hit = _ram.remove(url);
    if (hit != null) _ram[url] = hit;
    return hit;
  }

  void _putRam(String url, Uint8List bytes) {
    if (bytes.isEmpty || bytes.length > 2 * 1024 * 1024) return;
    final prev = _ram.remove(url);
    if (prev != null) _ramBytes -= prev.length;
    _ram[url] = bytes;
    _ramBytes += bytes.length;
    while (_ram.length > _maxRamEntries || _ramBytes > _maxRamBytes) {
      if (_ram.isEmpty) break;
      final oldestKey = _ram.keys.first;
      final removed = _ram.remove(oldestKey);
      if (removed != null) _ramBytes -= removed.length;
    }
  }

  Future<Uint8List?> fetch(
    String url, {
    String referer = '',
    String ua = '',
    String cookie = '',
  }) async {
    final clean = url.trim();
    if (!clean.startsWith('http://') && !clean.startsWith('https://')) return null;

    final ramHit = peekRam(clean);
    if (ramHit != null) return ramHit;

    final existing = _inFlight[clean];
    if (existing != null) return existing;

    final fut = _fetchUncached(clean, referer: referer, ua: ua, cookie: cookie);
    _inFlight[clean] = fut;
    try {
      return await fut;
    } finally {
      _inFlight.remove(clean);
    }
  }

  Future<Uint8List?> _fetchUncached(
    String url, {
    required String referer,
    required String ua,
    required String cookie,
  }) async {
    final dir = await _ensureDiskDir();
    final key = _hashKey(url);
    final diskFile = dir != null ? File('${dir.path}/$key.bin') : null;
    if (diskFile != null) {
      try {
        if (await diskFile.exists()) {
          final stat = await diskFile.stat();
          final ageMs = DateTime.now().millisecondsSinceEpoch - stat.modified.millisecondsSinceEpoch;
          if (ageMs < _diskTtlMs && stat.size > 0 && stat.size <= _maxSingleImageBytes) {
            final bytes = await diskFile.readAsBytes();
            _putRam(url, bytes);
            return bytes;
          }
        }
      } catch (_) {}
    }

    try {
      final hdrs = <String, String>{
        'Accept': 'image/avif,image/webp,image/apng,image/*,*/*;q=0.8',
        'User-Agent': ua.isNotEmpty
            ? ua
            : 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36',
        if (referer.isNotEmpty) 'Referer': referer,
        if (cookie.isNotEmpty) 'Cookie': cookie,
      };
      final res = await AurexHttp.shared.get(Uri.parse(url), headers: hdrs).timeout(const Duration(seconds: 7));
      if (res.statusCode < 200 || res.statusCode >= 300) return null;
      final bytes = res.bodyBytes;
      if (bytes.length < 32 || bytes.length > _maxSingleImageBytes) return null;
      final ct = (res.headers['content-type'] ?? '').toLowerCase();
      if (ct.contains('text/html') || ct.contains('application/json')) return null;

      _putRam(url, bytes);
      if (diskFile != null) {
        unawaited(diskFile.writeAsBytes(bytes, flush: false).catchError((_) => diskFile));
      }
      return bytes;
    } catch (_) {
      return null;
    }
  }

  Future<void> _pruneDiskIfNeeded() async {
    final dir = _diskDir;
    if (dir == null || !await dir.exists()) return;
    try {
      final now = DateTime.now().millisecondsSinceEpoch;
      final entries = <({File file, int size, int mtime})>[];
      var total = 0;
      await for (final entity in dir.list(followLinks: false)) {
        if (entity is! File) continue;
        final st = await entity.stat();
        final mtime = st.modified.millisecondsSinceEpoch;
        if (now - mtime > _diskTtlMs) {
          try { await entity.delete(); } catch (_) {}
          continue;
        }
        total += st.size;
        entries.add((file: entity, size: st.size, mtime: mtime));
      }
      if (total > _maxDiskBytes) {
        entries.sort((a, b) => a.mtime.compareTo(b.mtime));
        for (final e in entries) {
          if (total <= (_maxDiskBytes * 0.75).round()) break;
          try {
            await e.file.delete();
            total -= e.size;
          } catch (_) {}
        }
      }
    } catch (_) {}
  }

  void trim({bool aggressive = false}) {
    if (aggressive) {
      _ram.clear();
      _ramBytes = 0;
      unawaited(_pruneDiskIfNeeded());
      return;
    }
    while (_ram.length > 24 || _ramBytes > 4 * 1024 * 1024) {
      if (_ram.isEmpty) break;
      final k = _ram.keys.first;
      final v = _ram.remove(k);
      if (v != null) _ramBytes -= v.length;
    }
  }
}

class ImageExtractor {
  static final RegExp _extFmtRe = RegExp(r'\.(jpg|jpeg|png|webp|avif|gif|svg)(?:[?#]|$)', caseSensitive: false);

  static String detectFormat(String url) {
    final m = _extFmtRe.firstMatch(url);
    if (m != null) {
      final ext = (m.group(1) ?? '').toUpperCase();
      return ext == 'JPEG' ? 'JPG' : ext;
    }
    final low = url.toLowerCase();
    if (low.contains('format=webp') || low.contains('fm=webp')) return 'WEBP';
    if (low.contains('format=png') || low.contains('fm=png')) return 'PNG';
    if (low.contains('format=avif') || low.contains('fm=avif')) return 'AVIF';
    if (low.contains('format=gif')) return 'GIF';
    return 'JPG';
  }

  static String upgradeToFullRes(String rawUrl) {
    final u = rawUrl.trim();
    if (!u.startsWith('http://') && !u.startsWith('https://')) return u;
    final uri = Uri.tryParse(u);
    if (uri == null) return u;
    final host = uri.host.toLowerCase();

    if (host == 'pbs.twimg.com' && uri.path.contains('/media/')) {
      final qp = Map<String, String>.from(uri.queryParameters);
      qp['name'] = 'orig';
      return uri.replace(queryParameters: qp).toString();
    }
    if (host == 'i.pinimg.com') {
      return u.replaceFirst(RegExp(r'i\.pinimg\.com/(?:\d+x|736x|564x|474x|236x)/'), 'i.pinimg.com/originals/');
    }
    if (host == 'upload.wikimedia.org' && uri.path.contains('/thumb/')) {
      final m = RegExp(r'^(https?://upload\.wikimedia\.org/wikipedia/[^/]+)/thumb/([^/]+/[^/]+/[^/]+)/[^/]+$').firstMatch(u);
      if (m != null) return '${m.group(1)}/${m.group(2)}';
    }
    if (host.endsWith('.googleusercontent.com') && RegExp(r'=[whs]\d+[^/?#]*$').hasMatch(u)) {
      return u.replaceFirst(RegExp(r'=[whs]\d+[^/?#]*$'), '=s0');
    }
    if (host == 'preview.redd.it' || host == 'i.redd.it') {
      return u.replaceAll('&amp;', '&');
    }
    return u;
  }

  static Future<List<PageImageItem>> harvestFromWebView(
    AurexWebViewController web,
    String pageUrl, {
    List<String> extraUrls = const [],
    String ua = '',
    String cookie = '',
  }) async {
    final out = <PageImageItem>[];
    final seen = <String>{};

    void addItem(PageImageItem item) {
      final full = upgradeToFullRes(item.url);
      if (!full.startsWith('http://') && !full.startsWith('https://')) return;
      final key = full.split('#').first;
      if (!seen.add(key)) return;
      out.add(PageImageItem(
        url: full,
        thumbUrl: item.thumbUrl.isNotEmpty ? item.thumbUrl : item.url,
        width: item.width,
        height: item.height,
        alt: item.alt,
        format: detectFormat(full),
        source: item.source,
        referer: pageUrl,
        ua: item.ua.isNotEmpty ? item.ua : ua,
        cookie: cookie,
      ));
    }

    for (final raw in extraUrls) {
      final clean = raw.trim();
      if (clean.startsWith('http')) {
        addItem(PageImageItem(
          url: clean,
          thumbUrl: clean,
          width: 1080,
          height: 1080,
          source: 'og',
          referer: pageUrl,
          ua: ua,
          cookie: cookie,
        ));
      }
    }

    try {
      const js = r'''(function(){
try{
 var list=[],seen={};
 function abs(u){
  if(!u)return '';
  u=String(u).trim();
  if(!u||u.indexOf('data:')===0||u.indexOf('blob:')===0||u.indexOf('javascript:')===0)return '';
  try{return new URL(u,document.baseURI).href;}catch(e){return '';}
 }
 function bestSrcset(ss){
  if(!ss)return '';
  var parts=ss.split(','),bestU='',bestScore=-1;
  for(var i=0;i<parts.length;i++){
   var seg=parts[i].trim().split(/\s+/);
   if(!seg[0])continue;
   var sc=1;
   if(seg[1]){
    var v=parseFloat(seg[1]);
    if(!isNaN(v))sc=seg[1].indexOf('w')>=0?v:(v*1000);
   }
   if(sc>=bestScore){bestScore=sc;bestU=seg[0];}
  }
  return abs(bestU);
 }
 function push(u,th,w,h,alt,src){
  u=abs(u);
  if(!u||u.indexOf('http')!==0||seen[u])return;
  if(/\.(ico|cur)(\?|#|$)/i.test(u))return;
  if(/\/(pixel|spacer|blank|1x1|tracking|beacon)\./i.test(u))return;
  seen[u]=1;
  list.push({u:u,th:abs(th)||u,w:w||0,h:h||0,a:String(alt||'').trim().slice(0,80),s:src||'img'});
 }

 var metas=document.querySelectorAll('meta[property="og:image"],meta[property="og:image:secure_url"],meta[name="twitter:image"],meta[name="twitter:image:src"],link[rel="image_src"]');
 for(var i=0;i<metas.length;i++){
  var c=metas[i].getAttribute('content')||metas[i].getAttribute('href')||'';
  if(c)push(c,c,1200,630,document.title||'','og');
 }

 var imgs=document.querySelectorAll('img');
 for(var i=0;i<imgs.length&&list.length<120;i++){
  var im=imgs[i];
  var nw=im.naturalWidth||0,nh=im.naturalHeight||0;
  var r=im.getBoundingClientRect?im.getBoundingClientRect():{width:0,height:0};
  var rw=Math.round(r.width||0),rh=Math.round(r.height||0);
  var effW=Math.max(nw,rw),effH=Math.max(nh,rh);
  if(effW>0&&effH>0&&(effW<96||effH<96))continue;

  var best='';
  var pic=im.parentElement&&im.parentElement.tagName==='PICTURE'?im.parentElement:null;
  if(pic){
   var pSrcs=pic.querySelectorAll('source[srcset]');
   for(var j=0;j<pSrcs.length;j++){
    var cand=bestSrcset(pSrcs[j].getAttribute('srcset')||'');
    if(cand){best=cand;break;}
   }
  }
  if(!best)best=bestSrcset(im.getAttribute('srcset')||im.getAttribute('data-srcset')||'');
  if(!best){
   var lazyAttrs=['data-original','data-full-src','data-large-file','data-hi-res-src','data-zoom-image','data-src','data-lazy-src'];
   for(var k=0;k<lazyAttrs.length;k++){
    var lv=im.getAttribute(lazyAttrs[k]);
    if(lv&&lv.indexOf('data:')!==0){best=abs(lv);if(best)break;}
   }
  }
  var thumb=abs(im.currentSrc||im.getAttribute('src')||'');
  if(!best)best=thumb;
  if(best)push(best,thumb,nw||rw,nh||rh,im.alt||im.title||'',pic?'picture':'img');
 }

 var links=document.querySelectorAll('a[href]');
 for(var i=0;i<links.length&&list.length<130;i++){
  var h=links[i].getAttribute('href')||'';
  if(/\.(jpg|jpeg|png|webp|avif|gif)(\?|#|$)/i.test(h)){
   var innerImg=links[i].querySelector('img');
   push(h,innerImg?(innerImg.currentSrc||innerImg.src):h,0,0,links[i].textContent||'','link');
  }
 }

 var bgs=document.querySelectorAll('[style*="background-image"],figure,header,article div');
 var checked=0;
 for(var i=0;i<bgs.length&&checked<140&&list.length<140;i++){
  checked++;
  var el=bgs[i];
  var st=el.style&&el.style.backgroundImage?el.style.backgroundImage:'';
  if(!st||st==='none')continue;
  var m=st.match(/url\(["']?([^"')]+)["']?\)/i);
  if(!m||!m[1])continue;
  var r=el.getBoundingClientRect?el.getBoundingClientRect():{width:0,height:0};
  if(r.width>=160&&r.height>=120){
   push(m[1],m[1],Math.round(r.width),Math.round(r.height),'','bg');
  }
 }

 return JSON.stringify({ua:navigator.userAgent||'',items:list});
}catch(e){return '';}
})()''';

      final raw = await web.evaluateJs(js).timeout(const Duration(seconds: 3));
      if (raw.isNotEmpty && raw != 'null' && raw != '""') {
        dynamic decoded = await decodeJsonAsync(raw);
        if (decoded is String && decoded.isNotEmpty) decoded = await decodeJsonAsync(decoded);
        if (decoded is Map) {
          final domUa = ((decoded['ua'] as String?) ?? '').trim();
          final items = (decoded['items'] as List?)?.whereType<Map>().toList() ?? const [];
          for (final m in items) {
            final u = ((m['u'] as String?) ?? '').trim();
            if (!u.startsWith('http')) continue;
            addItem(PageImageItem(
              url: u,
              thumbUrl: ((m['th'] as String?) ?? '').trim(),
              width: (m['w'] as num?)?.toInt() ?? 0,
              height: (m['h'] as num?)?.toInt() ?? 0,
              alt: ((m['a'] as String?) ?? '').trim(),
              source: ((m['s'] as String?) ?? 'img').trim(),
              referer: pageUrl,
              ua: domUa.isNotEmpty ? domUa : ua,
              cookie: cookie,
            ));
          }
        }
      }
    } catch (_) {}

    out.sort((a, b) {
      final pa = b.pixelArea.compareTo(a.pixelArea);
      if (pa != 0) return pa;
      return a.source.compareTo(b.source);
    });
    return out;
  }

  static Future<int> batchDownloadImages(
    AurexDownloadManager downloads,
    List<PageImageItem> selected, {
    String pageTitle = '',
  }) async {
    if (selected.isEmpty) return 0;
    final cleanBase = pageTitle
        .replaceAll(RegExp(r'[\\/:*?"<>|\r\n\t]+'), ' ')
        .replaceAll(RegExp(r'\s+'), ' ')
        .trim();
    final prefix = cleanBase.isNotEmpty ? cleanBase.substring(0, cleanBase.length > 36 ? 36 : cleanBase.length) : 'Aurex_Image';
    var queued = 0;
    for (var i = 0; i < selected.length; i++) {
      final img = selected[i];
      final idxTag = selected.length > 1 ? ' ${i + 1}' : '';
      final title = (img.alt.isNotEmpty && selected.length == 1) ? img.alt : '$prefix$idxTag';
      await downloads.startDownload(
        url: img.url,
        title: title,
        mime: img.mimeType,
        userAgent: img.ua,
        referer: img.referer,
        cookie: img.cookie,
      );
      queued++;
    }
    return queued;
  }
}
