package com.aurex.browser

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale

// ── 1. Advanced Reader Mode (Progress bar, Read time, Fonts, Spacing, Themes) ──

internal object ReaderEngine {
    fun buildScript(accentHex: String): String = """(function(){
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
 var ac='$accentHex';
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
})()"""

    /** Extracts clean readable paragraphs for Text-to-Speech (works in normal pages AND Reader Mode). */
    const val EXTRACT_TEXT_JS = """(function(){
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
})()"""
}

// ── 2. Native Android Text-to-Speech Controller (Zero External Libraries) ───

internal class PageTts(ctx: Context) {
    private val appCtx = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var ready = false
    private var chunks: List<String> = emptyList()
    private var pendingStart = false

    var active by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var title by mutableStateOf("")
        private set
    var chunkIndex by mutableIntStateOf(0)
        private set
    var totalChunks by mutableIntStateOf(0)
        private set
    var speed by mutableFloatStateOf(1f)
        private set

    private val speeds = listOf(0.8f, 1f, 1.25f, 1.5f, 1.85f)

    fun start(pageTitle: String, rawText: String, onError: (String) -> Unit) {
        val list = splitChunks(rawText)
        if (list.isEmpty()) {
            onError("No readable text found on this page")
            return
        }
        chunks = list
        totalChunks = list.size
        chunkIndex = 0
        title = pageTitle.ifBlank { "Reading page" }
        active = true
        playing = true
        if (ready && engine != null) {
            speakCurrent()
        } else {
            pendingStart = true
            if (engine == null) {
                engine = TextToSpeech(appCtx) { status ->
                    main.post {
                        if (status == TextToSpeech.SUCCESS) {
                            ready = true
                            runCatching { engine?.language = Locale.getDefault() }
                            engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {}
                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    main.post { playing = false }
                                }
                                override fun onDone(utteranceId: String?) {
                                    main.post {
                                        if (!active || !playing) return@post
                                        val idx = utteranceId?.removePrefix("ax_tts_")?.toIntOrNull()
                                        if (idx != null && idx == chunkIndex) {
                                            if (chunkIndex + 1 < chunks.size) {
                                                chunkIndex++
                                                speakCurrent()
                                            } else {
                                                playing = false
                                            }
                                        }
                                    }
                                }
                            })
                            if (pendingStart && active) {
                                pendingStart = false
                                speakCurrent()
                            }
                        } else {
                            active = false
                            playing = false
                            pendingStart = false
                            onError("Text-to-speech unavailable on this device")
                        }
                    }
                }
            }
        }
    }

    private fun splitChunks(raw: String): List<String> {
        val out = ArrayList<String>()
        val paras = raw.split('\n')
        for (p in paras) {
            val clean = p.trim()
            if (clean.length < 4) continue
            if (clean.length <= 340) {
                out.add(clean)
            } else {
                var i = 0
                while (i < clean.length && out.size < 200) {
                    val end = (i + 320).coerceAtMost(clean.length)
                    var cut = end
                    if (end < clean.length) {
                        val dot = clean.lastIndexOf('.', end)
                        val sp = clean.lastIndexOf(' ', end)
                        cut = when {
                            dot > i + 120 -> dot + 1
                            sp > i + 80 -> sp
                            else -> end
                        }
                    }
                    val piece = clean.substring(i, cut).trim()
                    if (piece.isNotEmpty()) out.add(piece)
                    i = cut
                }
            }
            if (out.size >= 200) break
        }
        return out
    }

    private fun speakCurrent() {
        val tts = engine ?: return
        if (!ready || chunkIndex !in chunks.indices) return
        runCatching {
            tts.setSpeechRate(speed)
            val params = Bundle()
            tts.speak(chunks[chunkIndex], TextToSpeech.QUEUE_FLUSH, params, "ax_tts_$chunkIndex")
        }
    }

    fun togglePlay() {
        if (!active) return
        if (playing) {
            playing = false
            runCatching { engine?.stop() }
        } else {
            if (chunkIndex >= chunks.size) chunkIndex = 0
            playing = true
            speakCurrent()
        }
    }

    fun next() {
        if (!active || chunks.isEmpty()) return
        if (chunkIndex + 1 < chunks.size) {
            chunkIndex++
            playing = true
            speakCurrent()
        }
    }

    fun prev() {
        if (!active || chunks.isEmpty()) return
        chunkIndex = (chunkIndex - 1).coerceAtLeast(0)
        playing = true
        speakCurrent()
    }

    fun cycleSpeed() {
        val idx = speeds.indexOfFirst { kotlin.math.abs(it - speed) < 0.05f }.coerceAtLeast(0)
        speed = speeds[(idx + 1) % speeds.size]
        if (active && playing) speakCurrent()
    }

    fun stop() {
        active = false
        playing = false
        pendingStart = false
        chunks = emptyList()
        totalChunks = 0
        chunkIndex = 0
        runCatching { engine?.stop() }
    }

    fun release() {
        stop()
        runCatching { engine?.shutdown() }
        engine = null
        ready = false
    }
}

// ── 3. Offline Reading List (Native WebView MHT Archives) ───────────────────

data class ReadingItem(
    val id: String,
    val url: String,
    val title: String,
    val archivePath: String,
    val savedAt: Long,
    val readMinutes: Int = 1
) {
    fun file(): File = File(archivePath)
    fun exists(): Boolean = archivePath.isNotBlank() && File(archivePath).let { it.isFile && it.length() > 128L }
}

internal class ReadingListStore(ctx: Context) {
    private val appCtx = ctx.applicationContext
    private val sp = appCtx.getSharedPreferences("liquid", Context.MODE_PRIVATE)
    private val dir = File(appCtx.filesDir, "reading_list").apply { mkdirs() }
    val items = mutableStateListOf<ReadingItem>()

    init {
        load()
    }

    private fun load() {
        val raw = sp.getString("readingListJson", null) ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url")
                val path = o.optString("path")
                if (url.isBlank() || path.isBlank()) continue
                if (!File(path).exists()) continue
                items.add(
                    ReadingItem(
                        id = o.optString("id").ifBlank { url.hashCode().toString() },
                        url = url,
                        title = o.optString("title").ifBlank { hostOf(url) },
                        archivePath = path,
                        savedAt = o.optLong("at", 0L),
                        readMinutes = o.optInt("min", 1).coerceAtLeast(1)
                    )
                )
            }
        }
    }

    private fun persist() {
        val arr = JSONArray()
        items.take(80).forEach { it ->
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("url", it.url)
                    .put("title", it.title)
                    .put("path", it.archivePath)
                    .put("at", it.savedAt)
                    .put("min", it.readMinutes)
            )
        }
        sp.edit().putString("readingListJson", arr.toString()).apply()
    }

    fun isSaved(url: String): Boolean = items.any { it.url == url && it.exists() }

    fun saveWebView(web: WebView, url: String, title: String, onDone: (Boolean) -> Unit) {
        if (url.isBlank() || !url.startsWith("http", true)) {
            onDone(false)
            return
        }
        val safeId = "rl_" + System.currentTimeMillis().toString(36) + "_" + (url.hashCode() and 0xFFFF).toString(16)
        val outFile = File(dir, "$safeId.mht")
        // Estimate reading time quickly while saving the MHT archive
        web.evaluateJavascript(
            "(function(){try{var t=(document.body&&document.body.innerText||'').trim();return t?Math.max(1,Math.round(t.split(/\\s+/).length/210)):1;}catch(e){return 1;}})()"
        ) { rawMin ->
            val mins = rawMin?.trim()?.toIntOrNull()?.coerceIn(1, 120) ?: 1
            runCatching {
                web.saveWebArchive(outFile.absolutePath, false) { savedPath ->
                    val ok = !savedPath.isNullOrBlank() && File(savedPath).let { it.isFile && it.length() > 128L }
                    if (ok && savedPath != null) {
                        // Replace older copy for the same URL
                        items.filter { it.url == url }.forEach { old -> runCatching { old.file().delete() } }
                        items.removeAll { it.url == url }
                        items.add(
                            0,
                            ReadingItem(
                                id = safeId,
                                url = url,
                                title = title.ifBlank { hostOf(url) },
                                archivePath = savedPath,
                                savedAt = System.currentTimeMillis(),
                                readMinutes = mins
                            )
                        )
                        persist()
                    } else {
                        runCatching { outFile.delete() }
                    }
                    onDone(ok)
                }
            }.onFailure {
                runCatching { outFile.delete() }
                onDone(false)
            }
        }
    }

    fun remove(item: ReadingItem) {
        items.remove(item)
        runCatching { item.file().delete() }
        persist()
    }

    fun clearAll() {
        items.forEach { runCatching { it.file().delete() } }
        items.clear()
        persist()
    }
}

// ── 4. Bookmark Netscape HTML Import / Export (Chrome / Firefox / Safari) ───

internal object BookmarkCodec {
    private val H3_RX = Regex("""<H3[^>]*>(.*?)</H3>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val A_RX = Regex("""<A\s+[^>]*HREF\s*=\s*["']([^"']+)["'][^>]*>(.*?)</A>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val TAG_RX = Regex("""<[^>]+>""")

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun unesc(s: String): String = s
        .replace(TAG_RX, "")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .trim()

    fun exportHtml(bookmarks: List<Bookmark>): String {
        val sb = StringBuilder()
        sb.append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
        sb.append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
        sb.append("<TITLE>Aurex Bookmarks</TITLE>\n<H1>Aurex Bookmarks</H1>\n<DL><p>\n")
        val grouped = bookmarks.groupBy { it.folder.trim() }
        val ungrouped = grouped[""].orEmpty()
        ungrouped.forEach { b ->
            val sec = (if (b.time > 0L) b.time else System.currentTimeMillis()) / 1000L
            sb.append("    <DT><A HREF=\"").append(esc(b.url)).append("\" ADD_DATE=\"").append(sec).append("\">")
                .append(esc(b.title.ifBlank { hostOf(b.url) })).append("</A>\n")
        }
        grouped.filterKeys { it.isNotEmpty() }.toSortedMap(String.CASE_INSENSITIVE_ORDER).forEach { (folder, list) ->
            sb.append("    <DT><H3>").append(esc(folder)).append("</H3>\n    <DL><p>\n")
            list.forEach { b ->
                val sec = (if (b.time > 0L) b.time else System.currentTimeMillis()) / 1000L
                sb.append("        <DT><A HREF=\"").append(esc(b.url)).append("\" ADD_DATE=\"").append(sec).append("\">")
                    .append(esc(b.title.ifBlank { hostOf(b.url) })).append("</A>\n")
            }
            sb.append("    </DL><p>\n")
        }
        sb.append("</DL><p>\n")
        return sb.toString()
    }

    fun importHtml(raw: String): List<Bookmark> {
        val out = ArrayList<Bookmark>()
        val seen = HashSet<String>()
        var curFolder = ""
        val now = System.currentTimeMillis()
        for (line in raw.lines()) {
            val h3 = H3_RX.find(line)
            if (h3 != null) {
                val fn = unesc(h3.groupValues[1]).take(28)
                curFolder = if (fn.equals("Bookmarks bar", true) || fn.equals("Aurex Bookmarks", true) || fn.equals("Bookmarks", true)) "" else fn
                continue
            }
            if (line.contains("</DL>", ignoreCase = true)) {
                curFolder = ""
            }
            for (m in A_RX.findAll(line)) {
                val u = m.groupValues[1].trim()
                if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) continue
                if (!seen.add(u)) continue
                val title = unesc(m.groupValues[2]).ifBlank { hostOf(u) }
                out.add(Bookmark(u, title, now, curFolder))
                if (out.size >= 1500) return out
            }
        }
        return out
    }
}

// ── 5. Website-Specific Zoom Preferences ────────────────────────────────────

internal object SiteZoomPrefs {
    private const val KEY = "siteZoomMap"
    private var cache: LinkedHashMap<String, Int>? = null
    var version by mutableIntStateOf(0)
        private set

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("liquid", Context.MODE_PRIVATE)

    fun hostKey(urlOrHost: String?): String {
        val raw = urlOrHost.orEmpty().trim()
        if (raw.isEmpty()) return ""
        val h = if (raw.contains("://")) hostOf(raw) else raw
        return h.lowercase(Locale.US).removePrefix("www.")
    }

    @Synchronized
    private fun map(ctx: Context): LinkedHashMap<String, Int> {
        cache?.let { return it }
        val m = LinkedHashMap<String, Int>()
        val raw = sp(ctx).getString(KEY, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val o = JSONObject(raw)
                val ks = o.keys()
                while (ks.hasNext()) {
                    val k = ks.next()
                    val v = o.optInt(k, 0)
                    if (k.isNotBlank() && v in 60..200) m[k] = v
                }
            }
        }
        cache = m
        return m
    }

    @Synchronized
    fun get(ctx: Context, urlOrHost: String?): Int? {
        val k = hostKey(urlOrHost)
        if (k.isEmpty()) return null
        return map(ctx)[k]
    }

    fun effectiveZoom(ctx: Context, urlOrHost: String?, globalZoom: Int): Int =
        get(ctx, urlOrHost) ?: globalZoom

    @Synchronized
    fun set(ctx: Context, urlOrHost: String?, zoom: Int?) {
        val k = hostKey(urlOrHost)
        if (k.isEmpty()) return
        val m = LinkedHashMap(map(ctx))
        if (zoom == null) m.remove(k) else m[k] = zoom.coerceIn(60, 200)
        val obj = JSONObject()
        m.entries.take(64).forEach { (h, v) -> obj.put(h, v) }
        cache = m
        sp(ctx).edit().putString(KEY, obj.toString()).apply()
        version++
    }

    @Synchronized
    fun clearAll(ctx: Context) {
        cache = LinkedHashMap()
        sp(ctx).edit().remove(KEY).apply()
        version++
    }
}

// ── 6. Custom Search Engine Management ──────────────────────────────────────

internal object CustomSearchEngines {
    private const val KEY = "customSearchEngines"
    private var cache: List<SearchEngine>? = null
    var version by mutableIntStateOf(0)
        private set

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("liquid", Context.MODE_PRIVATE)

    @Synchronized
    fun customList(ctx: Context): List<SearchEngine> {
        cache?.let { return it }
        val out = ArrayList<SearchEngine>()
        val raw = sp(ctx).getString(KEY, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val n = o.optString("n").trim()
                    val u = o.optString("u").trim()
                    if (n.isNotEmpty() && u.startsWith("http", true)) out.add(SearchEngine(n, u))
                }
            }
        }
        cache = out
        return out
    }

    fun all(ctx: Context): List<SearchEngine> = ENGINES + customList(ctx)

    fun buildQueryUrl(engine: SearchEngine, query: String): String {
        val enc = URLEncoder.encode(query, "UTF-8")
        return if (engine.url.contains("%s")) engine.url.replace("%s", enc)
        else engine.url + enc
    }

    @Synchronized
    fun add(ctx: Context, name: String, urlTemplate: String): Boolean {
        val cleanName = name.trim().take(28)
        var cleanUrl = urlTemplate.trim()
        if (cleanName.isEmpty() || cleanUrl.isEmpty()) return false
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            cleanUrl = "https://$cleanUrl"
        }
        if (runCatching { java.net.URI(cleanUrl.replace("%s", "test")).host }.getOrNull().isNullOrBlank()) return false
        val next = customList(ctx).filterNot { it.name.equals(cleanName, true) } + SearchEngine(cleanName, cleanUrl)
        saveLocked(ctx, next.take(12))
        return true
    }

    @Synchronized
    fun remove(ctx: Context, name: String) {
        val next = customList(ctx).filterNot { it.name.equals(name, true) }
        saveLocked(ctx, next)
    }

    @Synchronized
    fun clearAll(ctx: Context) {
        saveLocked(ctx, emptyList())
    }

    private fun saveLocked(ctx: Context, list: List<SearchEngine>) {
        cache = list
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("n", it.name).put("u", it.url)) }
        sp(ctx).edit().putString(KEY, arr.toString()).apply()
        version++
    }
}

// ── 7. Native Android Print & Export Webpage to PDF ─────────────────────────

internal object WebPrintHelper {
    fun printOrPdf(ctx: Context, web: WebView, title: String): Boolean = runCatching {
        val pm = ctx.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return false
        val jobName = title.ifBlank { "Aurex Webpage" }.take(64)
        val adapter = web.createPrintDocumentAdapter(jobName)
        pm.print(jobName, adapter, PrintAttributes.Builder().build())
        true
    }.getOrDefault(false)
}
