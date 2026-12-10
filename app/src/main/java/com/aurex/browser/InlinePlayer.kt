package com.aurex.browser

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.json.JSONTokener

/** What the page's own player offers (YouTube API / JW Player / hls.js), read through PIP_JS qualities(). */
private class PageQualities(
    /** Page-side id per row ("auto", "hd1080", "3" ...), same order as [choices]. */
    val ids: List<String>,
    /** Rows for the quality panel of PlayerScreen (only label / height are used). */
    val choices: List<YtDlpEngine.StreamChoice>,
    val index: Int,
    /** 1440p / 4K / 8K heights the video has but the mobile player does not list (read from the page at once). */
    val extra: List<Int> = emptyList(),
    /** Source kind from PIP_JS qualities(): "yt" | "jw" | "vjs" | "hls" | "dom". */
    val kind: String = ""
)

private fun parsePageQualities(raw: String?): PageQualities? {
    val txt = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
    val o = runCatching { JSONObject(txt) }.getOrNull() ?: return null
    val arr = o.optJSONArray("l") ?: return null
    if (arr.length() < 2) return null                      // one level = nothing to choose
    val auto = o.optInt("a", 1) == 1
    val current = o.optString("c")
    val autoNow = MediaTools.qualityLabel(o.optInt("w"), o.optInt("h"))
    val ids = ArrayList<String>()
    val rows = ArrayList<YtDlpEngine.StreamChoice>()
    ids.add("auto")
    rows.add(YtDlpEngine.StreamChoice(if (auto && autoNow.isNotBlank()) "Auto $autoNow" else "Auto", 0, "", null))
    var index = 0
    for (i in 0 until arr.length()) {
        val q = arr.optJSONObject(i) ?: continue
        val id = q.optString("i")
        val h = q.optInt("h")
        if (id.isBlank() || h <= 0) continue
        if (!DeviceCaps.supportsHeight(h)) continue          // a quality this phone cannot play is not listed
        if (!auto && id == current) index = rows.size
        ids.add(id)
        rows.add(YtDlpEngine.StreamChoice(MediaTools.labelForHeight(h), h, "", null))
    }
    if (rows.size < 3) return null
    val xs = ArrayList<Int>()
    o.optJSONArray("x")?.let { a -> for (i in 0 until a.length()) a.optInt(i).takeIf { it >= 1440 && DeviceCaps.supportsHeight(it) }?.let { xs.add(it) } }
    return PageQualities(ids, rows, index, xs, o.optString("k"))
}

private class PageCaptionsState(
    val tracks: List<Subtitles.SubtitleOption>,
    val ytOn: Boolean,
    val ytLang: String,
    val ytAuto: Boolean
)

private fun parsePageCaptions(raw: String?): PageCaptionsState? {
    val txt = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
    val o = runCatching { JSONObject(txt) }.getOrNull() ?: return null
    val arr = o.optJSONArray("l")
    val out = ArrayList<Subtitles.SubtitleOption>(arr?.length() ?: 0)
    if (arr != null) {
        for (i in 0 until arr.length()) {
            val c = arr.optJSONObject(i) ?: continue
            val id = c.optString("i").trim()
            val url = c.optString("u").trim()
            val lang = c.optString("l").trim()
            val rawLabel = c.optString("n").trim()
            if (id.isEmpty() || (rawLabel.isEmpty() && url.isEmpty())) continue
            val label = rawLabel.ifBlank {
                if (lang.isNotEmpty()) Subtitles.languageName(lang)
                else Subtitles.labelFromUrl(url, out.size)
            }
            out.add(
                Subtitles.SubtitleOption(
                    id = id,
                    label = label,
                    lang = lang,
                    url = url,
                    isAuto = c.optInt("a", 0) == 1,
                    source = c.optString("s").trim()
                )
            )
        }
    }
    return PageCaptionsState(
        tracks = out,
        ytOn = o.optInt("ytOn", 0) == 1,
        ytLang = o.optString("ytLang").trim(),
        ytAuto = o.optInt("ytAuto", 0) == 1
    )
}

private val AUTO_TAG_RE = Regex("""\s*\([^)]*auto[^)]*\)""", RegexOption.IGNORE_CASE)

private fun canonicalSubKey(opt: Subtitles.SubtitleOption): String {
    val base = opt.lang.replace('_', '-').substringBefore('-').trim().lowercase()
    val isA = opt.isAuto || opt.label.contains("auto", ignoreCase = true)
    if (base.isNotEmpty()) return "$base|${if (isA) 1 else 0}"
    val cleanLbl = opt.label
        .replace(AUTO_TAG_RE, "")
        .trim().lowercase()
    return "$cleanLbl|${if (isA) 1 else 0}"
}

private fun parsePageAudioTracks(raw: String?): Pair<List<String>, Int>? {
    val txt = runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
    val o = runCatching { JSONObject(txt) }.getOrNull() ?: return null
    val arr = o.optJSONArray("l") ?: return null
    if (arr.length() < 2) return null
    val list = ArrayList<String>(arr.length())
    for (i in 0 until arr.length()) {
        val t = arr.optJSONObject(i) ?: continue
        val name = t.optString("n").trim()
        if (name.isNotEmpty()) list.add(name)
    }
    if (list.size < 2) return null
    val cur = o.optInt("c", 0).coerceIn(0, list.lastIndex)
    return list to cur
}

/**
 * THE built-in player (PlayerScreen) shown over the page's own, already playing <video>.
 * Same look, gestures and tools as the full player; nothing is loaded, so nothing can buffer or pause.
 * The page video is made full-window by PIP_JS enter() (BrowserState.openPlayer / onShowCustomView).
 */
@Composable
fun InlinePlayerHost(s: BrowserState, pipMode: Boolean = false) {
    val ctx = LocalContext.current
    val act = ctx as? Activity
    val prefs = remember { ctx.getSharedPreferences("liquid", Context.MODE_PRIVATE) }
    val player = remember { WebVideoPlayer(s) }
    val scope = rememberCoroutineScope()
    val tab = s.tabs.getOrNull(s.current)
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    // Quality of online streams. 1) the page's own player lists its qualities (YouTube & co): picking one switches
    // the page video itself, nothing reloads. 2) no list from the page: the HLS ladder / engine heights (other video
    // sites); picking one opens the full player at that quality, continuing from the same position.
    var pageQ by remember { mutableStateOf<PageQualities?>(null) }
    var ytAudioTracks by remember { mutableStateOf<List<String>>(emptyList()) }
    var ytAudioIdx by remember { mutableIntStateOf(0) }
    var ytAudioLockUntil by remember { mutableLongStateOf(0L) }
    var ytSubs by remember { mutableStateOf<List<Subtitles.SubtitleOption>>(emptyList()) }
    var pageSubs by remember { mutableStateOf<List<Subtitles.SubtitleOption>>(emptyList()) }
    var hlsSubs by remember { mutableStateOf<List<Subtitles.SubtitleOption>>(emptyList()) }
    var engineSubs by remember { mutableStateOf<List<Subtitles.SubtitleOption>>(emptyList()) }
    var sniffedSubs by remember { mutableStateOf<List<Subtitles.SubtitleOption>>(emptyList()) }
    var selectedSubId by remember { mutableStateOf("") }
    var selectedSubKey by remember { mutableStateOf("") }
    var loadedSubCues by remember { mutableStateOf<List<Subtitles.Cue>>(emptyList()) }
    var loadedSubName by remember { mutableStateOf("") }
    var subLoading by remember { mutableStateOf(false) }
    var subFetchSeq by remember { mutableIntStateOf(0) }
    var ytCapSyncLockUntil by remember { mutableLongStateOf(0L) }
    var ytWebCapOn by remember { mutableStateOf(false) }
    var ytWebCapLang by remember { mutableStateOf("") }
    var ytWebCapAuto by remember { mutableStateOf(false) }
    var ytWebCapKnown by remember { mutableStateOf(false) }
    // row picked from the fallback list: shown at once; cleared when the video's real height changes
    var pickedIdx by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(tab?.videoHeight) { pickedIdx = null }
    // Auto-apply saved per-website (or global preferred) video quality once per video!
    // Supports Auto, Best (highest available), and explicit resolutions (including seamless 4K YouTube handoff).
    var appliedPrefUrl by remember { mutableStateOf("") }
    var promotedHiResUrl by remember { mutableStateOf("") }
    // true from the tap on a quality until the page video really plays the new one: buffer screen at once (dimmed last
    // picture + spinner), the controls stay put, nothing flickers. Never longer than 12 s.
    var switching by remember { mutableStateOf(false) }
    var switchAt by remember { mutableLongStateOf(0L) }
    var switchFromMs by remember { mutableLongStateOf(0L) }
    fun startSwitching() {
        switchAt = android.os.SystemClock.uptimeMillis()
        switchFromMs = player.currentPosition
        switching = true
    }
    LaunchedEffect(switching) {
        if (!switching) return@LaunchedEffect
        while (true) {
            delay(100)
            val waited = android.os.SystemClock.uptimeMillis() - switchAt
            val ready = player.playbackState == androidx.media3.common.Player.STATE_READY
            val moved = kotlin.math.abs(player.currentPosition - switchFromMs)
            val paused = !player.playWhenReady
            // done: the video really runs on past the tap point (a paused one has just settled)
            // (the page reports s:1 while it holds the video for the switch: the buffer screen stays up until it plays on)
            if ((waited > 450 && ready && !player.pageSwitching && (moved > 200 || (paused && waited > 700))) || waited > 14_000) break
        }
        switching = false
    }
    LaunchedEffect(Unit) {
        var pending = 0L
        while (true) {
            val web = s.tabs.getOrNull(s.current)?.web
            val now = android.os.SystemClock.uptimeMillis()
            if (web != null && (pending == 0L || now - pending > 4000L)) runCatching {
                pending = now                                   // one request at a time (busy pages answer slowly)
                web.evaluateJavascript("(function(){try{return window.__lqPip.qualities();}catch(e){return '';}})()") { raw ->
                    pending = 0L
                    pageQ = parsePageQualities(raw)
                }
                val curTabSnap = s.tabs.getOrNull(s.current)
                val isYtNow = YtDlpEngine.isYoutubeUrl(curTabSnap?.url)
                web.evaluateJavascript("(function(){try{return window.__lqPip.captions();}catch(e){return '';}})()") { rawC ->
                    val st = parsePageCaptions(rawC)
                    if (st != null) {
                        if (st.tracks != pageSubs) pageSubs = st.tracks
                        if (isYtNow && android.os.SystemClock.uptimeMillis() >= ytCapSyncLockUntil) {
                            ytWebCapKnown = true
                            ytWebCapOn = st.ytOn
                            ytWebCapLang = st.ytLang
                            ytWebCapAuto = st.ytAuto
                        }
                    }
                }
                if (curTabSnap != null) {
                    val netUrls = synchronized(curTabSnap.subUrls) { curTabSnap.subUrls.keys.toList() }
                    val builtNet = netUrls.mapIndexedNotNull { idx, u ->
                        if (isYtNow && u.contains("/api/timedtext", ignoreCase = true)) return@mapIndexedNotNull null
                        val parsedUri = runCatching { android.net.Uri.parse(u) }.getOrNull()
                        val uLang = parsedUri?.getQueryParameter("tlang")?.takeIf { it.isNotBlank() }
                            ?: parsedUri?.getQueryParameter("lang")?.takeIf { it.isNotBlank() }.orEmpty()
                        val uAuto = parsedUri?.getQueryParameter("kind").equals("asr", ignoreCase = true)
                        Subtitles.SubtitleOption(
                            id = "net:$idx",
                            label = Subtitles.labelFromUrl(u, idx),
                            lang = uLang,
                            url = u,
                            isAuto = uAuto,
                            source = "net"
                        )
                    }
                    if (builtNet != sniffedSubs) sniffedSubs = builtNet
                }
                val curU = curTabSnap?.url
                if (YtDlpEngine.isYoutubeUrl(curU)) {
                    web.evaluateJavascript("(function(){try{return window.__lqPip.audioTracks();}catch(e){return '';}})()") { rawA ->
                        val parsed = parsePageAudioTracks(rawA)
                        val lockedAud = android.os.SystemClock.uptimeMillis() < ytAudioLockUntil
                        if (parsed != null) {
                            ytAudioTracks = parsed.first
                            if (!lockedAud) ytAudioIdx = parsed.second
                        } else if (!lockedAud) {
                            ytAudioTracks = emptyList()
                            ytAudioIdx = 0
                        }
                    }
                } else if (ytAudioTracks.isNotEmpty()) {
                    ytAudioTracks = emptyList()
                    ytAudioIdx = 0
                }
            }
            delay(1200)
        }
    }
    // Fallback sources, used only when the page's own player gives no list (e.g. Pornhub, xHamster, other HLS sites):
    //  a) the HLS ladder of the stream the page is playing (one small request, no engine),
    //  b) every height the engine finds for the page (the same list the download quality sheet uses).
    var hlsQ by remember { mutableStateOf<List<DownloadManager.HlsVariant>>(emptyList()) }
    var engineH by remember { mutableStateOf<List<Int>>(emptyList()) }
    // muxed (video + audio in one URL) renditions per height: these can be switched inside the page video
    var engineUrls by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    // Page address of the video the three lists above belong to. YouTube keeps this player open while it
    // moves on to the next video, so a different video must reset them (a 4K row of the OLD video would
    // otherwise be offered for a video that has no 4K).
    var listFor by remember { mutableStateOf("") }
    LaunchedEffect(tab?.url) {
        ytAudioLockUntil = 0L
        ytAudioTracks = emptyList()
        ytAudioIdx = 0
        ytSubs = emptyList()
        hlsQ = emptyList()
        pageSubs = emptyList()
        hlsSubs = emptyList()
        engineSubs = emptyList()
        sniffedSubs = emptyList()
        selectedSubId = ""
        selectedSubKey = ""
        loadedSubCues = emptyList()
        loadedSubName = ""
        subLoading = false
        ytCapSyncLockUntil = 0L
        ytWebCapKnown = false
        ytWebCapOn = false
        ytWebCapLang = ""
        ytWebCapAuto = false
        player.liveCaptionLines.value = emptyList()
        if (!YtDlpEngine.isYoutubeUrl(tab?.url)) {
            s.pipCommand("setCaption('')")
        }
    }
    // 1. Instant 0ms reactive HLS quality + subtitle scanner (EXACT 1:1 parity with Downloads — uses tab.hlsText inline playlists!)
    val hlsVer = tab?.hlsCatalogVersion ?: 0
    LaunchedEffect(tab?.url, hlsVer) {
        val t = s.tabs.getOrNull(s.current) ?: return@LaunchedEffect
        val page = t.url
        if (YtDlpEngine.isYoutubeUrl(page)) return@LaunchedEffect
        val ua = t.web?.settings?.userAgentString
        val media = s.playableMedia(t)
        val inlineKeys = synchronized(t.hlsText) { t.hlsText.keys.toList().asReversed() }
        val hlsCandidates = buildList {
            t.hlsMasterUrls.toList().asReversed().forEach { add(it) }
            inlineKeys.forEach { add(it) }
            if (media != null && (media in t.hlsUrls || mediaKind(media) == "HLS")) add(media)
            t.hlsUrls.toList().asReversed().take(4).forEach { add(it) }
        }.distinct()
        if (hlsCandidates.isEmpty()) return@LaunchedEffect
        Thread {
            var best: List<DownloadManager.HlsVariant> = emptyList()
            var foundHlsSubs: List<Subtitles.SubtitleOption> = emptyList()
            for (cand in hlsCandidates) {
                val hlsRef = t.mediaRef[cand] ?: page
                val ck = if (t.incognito) null else (siteCookie(cand) ?: siteCookie(page))
                val inlineTxt = synchronized(t.hlsText) { t.hlsText[cand] }
                if (foundHlsSubs.isEmpty() && !cand.startsWith("blob:", true)) {
                    foundHlsSubs = Subtitles.parseHlsSubtitles(cand, ua, hlsRef, ck)
                }
                val v = runCatching {
                    s.downloads.listHlsVariants(cand, ua, hlsRef, ck, inlinePlaylist = inlineTxt)
                }.getOrDefault(emptyList())
                if (v.size > best.size) best = v
                if (best.size > 1 && (foundHlsSubs.isNotEmpty() || cand.startsWith("blob:", true))) break
            }
            if (best.size > 1 || foundHlsSubs.isNotEmpty()) {
                act?.runOnUiThread {
                    if (s.tabs.getOrNull(s.current)?.url == page) {
                        if (best.size > 1) hlsQ = best
                        if (foundHlsSubs.isNotEmpty()) hlsSubs = foundHlsSubs
                    }
                }
            }
        }.start()
    }

    // 2. YouTube & engine quality / subtitle discovery
    LaunchedEffect(tab?.url, tab?.title) {
        val t0 = s.tabs.getOrNull(s.current) ?: return@LaunchedEffect
        val isYtPage = YtDlpEngine.isYoutubeUrl(t0.url)
        if (!isYtPage) delay(250L)
        if (pageQ != null && !isYtPage) {
            if (t0.url.startsWith("http", true)) listFor = t0.url
            if (!t0.incognito) {
                YtDlpEngine.peekCached(t0.url)?.subtitles?.takeIf { it.isNotEmpty() }?.let { engineSubs = it }
            }
            return@LaunchedEffect
        }
        val t = s.tabs.getOrNull(s.current) ?: return@LaunchedEffect
        VideoPage.resolve(t) { page, _ ->
            if (page == listFor) return@resolve          // same video as the lists already shown
            listFor = page
            val ytVidId = YtThumb.idOf(page) ?: YtThumb.idOf(t.url)
            if (!ytVidId.isNullOrBlank()) {
                Thread {
                    val foundYt = Subtitles.fetchYoutubeTracks(ytVidId)
                    if (foundYt.isNotEmpty()) {
                        act?.runOnUiThread {
                            if (listFor == page) ytSubs = foundYt
                        }
                    }
                }.start()
            }
            engineH = emptyList(); engineUrls = emptyMap()
            if (isHandsOffHost(page) || isNoCookieReplayHost(page) || (!YtDlpEngine.isQualitySite(page) && !YtDlpEngine.canTry(page))) return@resolve
            fun take(m: YtDlpEngine.ResolvedMedia) {
                if (m.subtitles.isNotEmpty()) engineSubs = m.subtitles
                val hs = (m.heights + m.choices.map { DeviceCaps.tier(it) })
                    .filter { it > 0 && DeviceCaps.supportsHeight(it) }.distinct().sortedDescending()
                if (hs.size > 1) {
                    engineH = hs
                    engineUrls = m.choices
                        .filter { it.height > 0 && it.video.isNotBlank() && it.audio == null && !it.video.startsWith("blob:") }
                        .groupBy { DeviceCaps.tier(it) }.mapValues { (_, l) -> l.first().video }
                }
            }
            val cached = if (t.incognito) null else YtDlpEngine.peekCached(page)
            if (cached != null) { take(cached); return@resolve }
            val cookies = if (t.incognito) null else siteCookie(page)
            Thread {
                val r = runCatching {
                    if (t.incognito) YtDlpEngine.resolveStreams(ctx.applicationContext, page, null)
                    else YtDlpEngine.resolveCached(ctx.applicationContext, page, cookies)
                }.getOrNull()
                act?.runOnUiThread {
                    if (listFor != page) return@runOnUiThread       // the video changed while looking
                    if (r != null) take(r) else listFor = ""         // failed: the next change may try again
                }
            }.start()
        }
    }
    val fallbackRows: List<YtDlpEngine.StreamChoice> =
        if (hlsQ.size > 1) hlsQ.filter { !MediaTools.tooSharp(it.width, it.height) && DeviceCaps.supportsHeight(DeviceCaps.tierOf(it.width, it.height)) }.map {
            val t = DeviceCaps.tierOf(it.width, it.height)
            YtDlpEngine.StreamChoice(MediaTools.heightText(t), it.height, it.url, null, hls = true, width = it.width)
        }
        else engineH.map { h -> YtDlpEngine.StreamChoice(MediaTools.labelForHeight(h), h, engineUrls[h].orEmpty(), null) }
    val usingHls = pageQ == null && hlsQ.size > 1
    // 1440p / 4K / 8K that the video has but the page's own player does not offer (YouTube in a WebView):
    // shown as extra rows right under "Auto"; picking one plays that quality in the full player.
    val pageNow = pageQ
    val pageMaxH = pageNow?.choices?.maxOfOrNull { it.height } ?: 0
    val extraHigh: List<YtDlpEngine.StreamChoice> =
        if (pageNow != null && pageMaxH > 0 && YtDlpEngine.isYoutubeUrl(tab?.url))
            (pageNow.extra + engineH).filter { it > pageMaxH && it >= 1440 && DeviceCaps.supportsHeight(it) }.distinct().sortedDescending()
                .map { YtDlpEngine.StreamChoice(MediaTools.labelForHeight(it), it, "", null) }
        else emptyList()
    val qRows = if (pageNow != null) {
        if (extraHigh.isEmpty()) pageNow.choices
        else listOf(pageNow.choices[0]) + extraHigh + pageNow.choices.drop(1)
    } else fallbackRows
    val qIndex = if (pageNow != null) {
        if (pageNow.index > 0) pageNow.index + extraHigh.size else pageNow.index
    } else {
        pickedIdx
            ?: fallbackRows.indexOfFirst { it.height > 0 && DeviceCaps.tier(it) == DeviceCaps.tierOf(tab?.videoWidth ?: 0, tab?.videoHeight ?: 0) }
    }

    LaunchedEffect(pageNow, extraHigh, hlsQ, tab?.url) {
        val t = s.tabs.getOrNull(s.current) ?: return@LaunchedEffect
        val curUrl = t.url
        if (curUrl.isBlank()) return@LaunchedEffect
        val wantH = SiteQualityPrefs.preferredFor(ctx, curUrl)
        if (wantH <= 0) return@LaunchedEffect
        val wantBest = SiteQualityPrefs.isBest(wantH)

        // 1. YouTube 4K / 1440p auto-upgrade: if m.youtube.com capped its mobile web player below
        //    the user's desired Best / 4K / 1440p quality, seamlessly hand off to the hardware 4K player!
        if (extraHigh.isNotEmpty() && promotedHiResUrl != curUrl && (wantBest || wantH >= 1440)) {
            val targetExtra = if (wantBest) {
                extraHigh.firstOrNull()?.height
            } else {
                extraHigh.firstOrNull { it.height == wantH }?.height
                    ?: extraHigh.filter { it.height in 1..wantH }.maxByOrNull { it.height }?.height
            }
            if (targetExtra != null && targetExtra > pageMaxH) {
                promotedHiResUrl = curUrl
                appliedPrefUrl = curUrl
                s.openAdvancedPlayer(ctx, t, targetExtra)
                return@LaunchedEffect
            }
        }

        // 2. Seamless page-native quality APIs ONLY (YouTube / JW Player / Video.js / hls.js).
        //    NEVER destructively overwrite v.src (`dom` / fallback `switchPageSource`) automatically on open:
        //    on MSE players like xHamster (xplayer), mutating v.src tears down the active blob: stream,
        //    resets playback to 00:00, pauses, and triggers a full re-buffer. Manual user picks still work below!
        if (pageNow != null && appliedPrefUrl != curUrl) {
            appliedPrefUrl = curUrl
            if (pageNow.kind == "dom") return@LaunchedEffect
            val matchIdx = if (wantBest) {
                pageNow.choices.withIndex().filter { it.value.height > 0 }.maxByOrNull { it.value.height }?.index
            } else {
                pageNow.choices.indexOfFirst { it.height == wantH }.takeIf { it > 0 }
                    ?: pageNow.choices.withIndex().filter { it.value.height in 1..wantH }.maxByOrNull { it.value.height }?.index
                    ?: pageNow.choices.withIndex().filter { it.value.height > wantH }.minByOrNull { it.value.height }?.index
            }
            val targetH = matchIdx?.let { pageNow.choices.getOrNull(it)?.height } ?: 0
            val curTier = DeviceCaps.tierOf(t.videoWidth, t.videoHeight)
            val alreadyAtTarget = curTier > 0 && targetH > 0 && curTier == targetH
            if (matchIdx != null && matchIdx != pageNow.index && !alreadyAtTarget) {
                pageNow.ids.getOrNull(matchIdx)?.let { id ->
                    player.beginSwitch()
                    s.pipCommand("setQuality('" + id.filter { it.isLetterOrDigit() } + "')")
                    pageQ = PageQualities(pageNow.ids, pageNow.choices, matchIdx, pageNow.extra, pageNow.kind)
                }
            }
            return@LaunchedEffect
        }
    }

    val hostTabId = remember(tab?.id) { tab?.id ?: -1 }
    val hostTabPrivate = remember(tab?.id, tab?.incognito) { tab?.incognito == true }
    fun recordInlineOnlineWatch() {
        if (hostTabPrivate) return
        val curT = s.tabs.getOrNull(s.current) ?: return
        if (curT.id != hostTabId || curT.incognito || !s.saveOnlineVideoHistory || !player.hasRealReading) return
        val u = listFor.takeIf {
            (it.startsWith("http://", true) || it.startsWith("https://", true)) &&
                (s.sameVideoOrPage(it, curT.url) || hostOf(it).equals(hostOf(curT.url), ignoreCase = true))
        } ?: curT.url
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) return
        val pos = player.currentPosition.coerceAtLeast(0L)
        val dur = player.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET && it > 0L }
            ?: (curT.videoDurationSec.coerceAtLeast(0) * 1000L)
        val vw = player.videoWidthState.takeIf { it > 0 } ?: curT.videoWidth
        val vh = player.videoHeightState.takeIf { it > 0 } ?: curT.videoHeight
        val bestStream = curT.hlsMasterUrls.lastOrNull() ?: s.playableMedia(curT)
        val streamRef = bestStream?.let { curT.mediaRef[it] } ?: u
        val streamIsHls = bestStream != null &&
            (bestStream in curT.hlsUrls || bestStream in curT.hlsMasterUrls || mediaKind(bestStream) == "HLS")
        MediaHubStore.recordOnlineWatch(
            ctx = ctx,
            pageUrl = u,
            streamUrl = bestStream,
            title = VideoPage.clean(curT.title),
            positionMs = pos,
            durationMs = dur,
            referer = streamRef,
            isPrivate = false,
            isHls = streamIsHls,
            desktopMode = curT.loadedDesktop ?: s.desktopOnFor(u, curT),
            playbackRate = player.playbackParameters.speed,
            videoWidth = vw,
            videoHeight = vh,
            trustedByPlayer = true
        )
    }

    // Live state of the page video, 4x a second. Paused automatically while in PiP.
    LaunchedEffect(pipMode) {
        if (pipMode) return@LaunchedEffect
        var tickCount = 0
        var savedOnce = false
        val mountAtMs = android.os.SystemClock.uptimeMillis()
        while (true) {
            player.refresh()
            val curTabNow = s.tabs.getOrNull(s.current)
            val elapsedWarmMs = android.os.SystemClock.uptimeMillis() - mountAtMs
            val pendMs = curTabNow?.pendingResumeVideoMs ?: -1L
            val nearTarget = pendMs <= 2_000L ||
                kotlin.math.abs(player.currentPosition - pendMs) < 12_000L ||
                elapsedWarmMs > 4_800L
            val realFrameReady = !player.inAdState && player.hasRenderedVideoFrame && nearTarget
            if (!s.inlineVideoReady && realFrameReady) {
                s.pipCommand("enter(true)")
                s.inlineVideoReady = true
            }
            val warmingResume = !s.inlineVideoReady || ((curTabNow?.pendingResumeVideoMs ?: -1L) >= 0L)
            val tabHasLiveMedia = curTabNow?.videoPlaying == true || curTabNow?.videoPaused == true || curTabNow?.videoActive == true
            if (!warmingResume && !tabHasLiveMedia && player.missCount > 35) { s.exitInlinePlayer(); break }
            tickCount++
            val readyToSave = player.hasRealReading && !player.inAdState && (player.currentPosition >= 500L || player.duration >= 5_000L)
            if (readyToSave && ((!savedOnce && tickCount >= 2) || (player.playWhenReady && tickCount % 26 == 0))) {
                savedOnce = true
                recordInlineOnlineWatch()
            }
            delay(if (PerfTier.low) 280L else 150L)
        }
    }
    // Bind Chromium's hardware VideoFrameSubmitter ONLY after a cold load (!inlineVideoReady -> true).
    // Reclaimed live videos (already ready at mount) skip the INVISIBLE bounce so playback never stutters or flashes black!
    val curOrientKey = tab?.url.orEmpty().ifBlank { "tab:${tab?.id ?: -1}" }
    var surfaceBoundKey by remember { mutableStateOf(if (s.inlineVideoReady) curOrientKey else "") }
    LaunchedEffect(s.inlineVideoReady, curOrientKey, pipMode) {
        if (!pipMode && s.inlineVideoReady && surfaceBoundKey != curOrientKey) {
            surfaceBoundKey = curOrientKey
            delay(70L)
            if (!s.pipMode && !s.pipEntering) {
                (s.tabs.getOrNull(s.current)?.web as? AurexWebView)?.reattachVideoSurface(forceVisibilityBounce = true)
                s.pipCommand("revive(false)")
            }
        }
    }
    var orientedForKey by remember { mutableStateOf("") }
    val liveVidW = player.videoWidthState.takeIf { it > 0 } ?: (tab?.videoWidth ?: 0)
    val liveVidH = player.videoHeightState.takeIf { it > 0 } ?: (tab?.videoHeight ?: 0)
    LaunchedEffect(curOrientKey, liveVidW, liveVidH, s.inlineWantLandscape, s.inlineWantPortrait, pipMode, s.inlinePipExpandSettling) {
        if (pipMode || s.inlinePipExpandSettling || orientedForKey == curOrientKey) return@LaunchedEffect
        val wantLand = s.inlineWantLandscape || (s.autoLandscape && liveVidW > 0 && liveVidH > 0 && liveVidW >= liveVidH)
        val wantPort = s.inlineWantPortrait || (liveVidW > 0 && liveVidH > 0 && liveVidH > liveVidW)
        if (!wantLand && !wantPort) return@LaunchedEffect
        orientedForKey = curOrientKey
        s.inlineWantLandscape = false
        s.inlineWantPortrait = false
        val targetIsLand = wantLand && !wantPort
        act?.requestedOrientation = if (targetIsLand) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }
    // Cancellation-proof failsafe so PiP-expand control hiding can NEVER get stuck!
    LaunchedEffect(s.inlinePipExpandSettling) {
        if (s.inlinePipExpandSettling) {
            delay(1_400L)
            s.inlinePipExpandSettling = false
        }
    }
    // Gently sync WebView layout after Portrait <-> Landscape flips WITHOUT bouncing INVISIBLE (zero black flash/pause!)
    var prevInlineLand by remember { mutableStateOf(landscape) }
    LaunchedEffect(landscape, pipMode) {
        if (pipMode || landscape == prevInlineLand) return@LaunchedEffect
        prevInlineLand = landscape
        delay(90L)
        if (!s.pipMode && !s.pipEntering) {
            (s.tabs.getOrNull(s.current)?.web as? AurexWebView)?.reattachVideoSurface(forceVisibilityBounce = false)
            s.pipCommand("revive(false);p.resume&&p.resume()")
        }
    }

    // Hide status bar whenever playing in InlinePlayer (skip while in PiP).
    DisposableEffect(landscape, pipMode) {
        val w = act?.window
        val c = w?.let { WindowCompat.getInsetsController(it, it.decorView) }
        if (!pipMode) {
            c?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (landscape) {
                c?.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                c?.hide(WindowInsetsCompat.Type.statusBars())
                if (act != null && SystemNavBarHelper.isGestureNavigation(act)) {
                    c?.hide(WindowInsetsCompat.Type.navigationBars())
                } else {
                    c?.show(WindowInsetsCompat.Type.navigationBars())
                }
            }
        }
        onDispose {
            if (!s.pipMode && !s.pipEntering) {
                c?.show(WindowInsetsCompat.Type.statusBars())
                if (act != null && SystemNavBarHelper.isGestureNavigation(act)) {
                    c?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    c?.hide(WindowInsetsCompat.Type.navigationBars())
                } else {
                    c?.show(WindowInsetsCompat.Type.navigationBars())
                }
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            recordInlineOnlineWatch()
            if (!s.inlinePlayer && !s.pipMode && !s.pipEntering && !OnlineVideoPip.active) {
                act?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                act?.window?.let { w -> val a = w.attributes; a.screenBrightness = -1f; w.attributes = a }
            }
        }
    }

    val isYtCurrent = YtDlpEngine.isYoutubeUrl(tab?.url) || YtDlpEngine.isYoutubeUrl(listFor)
    val mergedSubs = remember(isYtCurrent, pageSubs, ytSubs, hlsSubs, sniffedSubs, engineSubs) {
        val out = ArrayList<Subtitles.SubtitleOption>()
        val seenUrl = HashSet<String>()
        val seenKey = HashSet<String>()
        // On YouTube, match YouTube's exact real Captions list 1:1 (pageSubs first, ytSubs Innertube ONLY if pageSubs empty;
        // NEVER dump yt-dlp's auto-translated languages into YouTube's main Captions menu!).
        val ordered = if (isYtCurrent) {
            if (pageSubs.isNotEmpty()) listOf(pageSubs) else listOf(ytSubs)
        } else {
            listOf(pageSubs, hlsSubs, sniffedSubs, engineSubs)
        }
        for (srcList in ordered) {
            for (opt in srcList) {
                val uKey = opt.url.trim()
                if (uKey.isNotEmpty() && !seenUrl.add(uKey)) continue
                val cKey = canonicalSubKey(opt)
                if (!seenKey.add(cKey)) continue
                out.add(opt)
            }
        }
        out
    }

    // Reactive YouTube Web -> Aurex Player CC sync: if CC is ON in YouTube web player, highlight & show it here too!
    LaunchedEffect(isYtCurrent, ytWebCapKnown, ytWebCapOn, ytWebCapLang, ytWebCapAuto, mergedSubs) {
        if (!isYtCurrent || !ytWebCapKnown || android.os.SystemClock.uptimeMillis() < ytCapSyncLockUntil) return@LaunchedEffect
        if (!ytWebCapOn) {
            if (selectedSubId.isNotEmpty()) {
                selectedSubId = ""
                selectedSubKey = ""
                loadedSubCues = emptyList()
                loadedSubName = ""
                subLoading = false
                player.liveCaptionLines.value = emptyList()
            }
            return@LaunchedEffect
        }
        if (mergedSubs.isEmpty()) return@LaunchedEffect
        val wantBase = ytWebCapLang.replace('_', '-').substringBefore('-').lowercase()
        val match = mergedSubs.firstOrNull {
            it.lang.replace('_', '-').substringBefore('-').lowercase() == wantBase && it.isAuto == ytWebCapAuto
        } ?: mergedSubs.firstOrNull {
            it.lang.replace('_', '-').substringBefore('-').lowercase() == wantBase
        } ?: mergedSubs.firstOrNull() ?: return@LaunchedEffect
        val matchKey = canonicalSubKey(match)
        if (selectedSubId != match.id || selectedSubKey != matchKey) {
            selectedSubId = match.id
            selectedSubKey = matchKey
            loadedSubName = match.label
            loadedSubCues = emptyList()
            val safeLang = match.lang.replace("'", "")
            if (safeLang.isNotEmpty()) {
                s.pipCommand("syncYtCaption('$safeLang',${match.isAuto})")
            }
            val curT = s.tabs.getOrNull(s.current)
            val baseL = matchKey.substringBefore('|')
            val cachedRaw = curT?.let { tNow ->
                synchronized(tNow.ytSubPayloads) {
                    tNow.ytSubPayloads[matchKey]
                        ?: tNow.ytSubPayloads["$baseL|1"]
                        ?: tNow.ytSubPayloads["$baseL|0"]
                }
            }
            if (!cachedRaw.isNullOrBlank()) {
                Thread {
                    val parsed = Subtitles.parse(cachedRaw)
                    if (parsed.isNotEmpty()) {
                        act?.runOnUiThread {
                            if (selectedSubKey == matchKey) loadedSubCues = parsed
                        }
                    }
                }.start()
            } else if (match.url.startsWith("http", true)) {
                s.fetchCaptionViaPage(match.url) { rawText ->
                    if (selectedSubKey != matchKey || rawText.isBlank()) return@fetchCaptionViaPage
                    Thread {
                        val pageCues = Subtitles.parse(rawText)
                        if (pageCues.isNotEmpty()) {
                            act?.runOnUiThread {
                                if (selectedSubKey == matchKey && loadedSubCues.isEmpty()) loadedSubCues = pageCues
                            }
                        }
                    }.start()
                }
            }
        }
    }

    // Reactive live-intercepted YouTube timedtext cue parser: whenever YouTube's own player fetches signed captions,
    // parse & render them immediately with 120ms precision and full sync/style controls!
    val ytSubVer = tab?.ytSubVersion ?: 0
    LaunchedEffect(selectedSubKey, ytSubVer, isYtCurrent) {
        if (!isYtCurrent || selectedSubKey.isEmpty()) return@LaunchedEffect
        val curT = s.tabs.getOrNull(s.current) ?: return@LaunchedEffect
        val baseLang = selectedSubKey.substringBefore('|')
        val rawPayload = synchronized(curT.ytSubPayloads) {
            curT.ytSubPayloads[selectedSubKey]
                ?: curT.ytSubPayloads["$baseLang|1"]
                ?: curT.ytSubPayloads["$baseLang|0"]
        } ?: return@LaunchedEffect
        val myKey = selectedSubKey
        Thread {
            val cues = Subtitles.parse(rawPayload)
            if (cues.isNotEmpty()) {
                act?.runOnUiThread {
                    if (selectedSubKey == myKey) {
                        loadedSubCues = cues
                        subLoading = false
                    }
                }
            }
        }.start()
    }

    AurexTheme(
        accent = Color(s.effectiveAccent),
        glass = prefs.getFloat("glass", 0.86f),
        haptics = prefs.getBoolean("haptics", true),
        glow = prefs.getBoolean("glow", true),
        manageSystemBars = false,
        mode = ThemeModes.DARK
    ) {
        LaunchedEffect(Unit) {
            if (!s.inlineReturnToHub) Haptics.fire(null, Hx.WINDOW_OPEN)
        }
        // Black loading veil is ONLY for initial stream load (!inlineVideoReady); during PiP expand,
        // keep the live zooming video 100% visible and hide only the HUD controls (zero black Pause-button box!).
        val veilAlphaState = animateFloatAsState(
            targetValue = if (pipMode || s.inlineVideoReady) 0f else 1f,
            animationSpec = tween(durationMillis = if (PerfTier.low) 60 else 130, easing = AurexMotion.EaseEmphasizedStd),
            label = "inlineVideoVeil"
        )
        val hideControlsForPip = pipMode || s.inlinePipExpandSettling
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    val a = veilAlphaState.value.coerceIn(0f, 1f)
                    if (a > 0.004f) drawRect(Color.Black.copy(alpha = a))
                }
        ) {
        PlayerScreen(
            player = player,
            title = VideoPage.clean(tab?.title).ifBlank { "Video" },
            pageUrl = tab?.url,
            playUrl = tab?.url.orEmpty(),
            pipMode = hideControlsForPip,
            resolving = !hideControlsForPip && !s.inlineVideoReady,
            resolveError = null,
            canResolve = false,
            isLocal = qRows.size < 2,  // quality chip only when there is a real choice (online streams)
            choices = qRows,
            choiceIndex = qIndex,
            switching = switching,
            onChoice = { i ->
                val pq = pageQ
                if (pq != null) {
                    val shift = extraHigh.size
                    if (shift > 0 && i in 1..shift) {
                        // a quality only the engine knows (4K / 8K ...): the full player plays it from the same position
                        val t = s.tabs.getOrNull(s.current)
                        val eh = extraHigh[i - 1].height
                        if (t != null) {
                            if (!t.incognito) {
                                SiteQualityPrefs.setForHost(ctx, t.url, eh)
                                s.siteQualityVersion++
                            }
                            s.openAdvancedPlayer(ctx, t, eh)
                        }
                    } else {
                        val pi = if (i > shift) i - shift else i
                        pq.ids.getOrNull(pi)?.let { id ->
                            val pickedH = pq.choices.getOrNull(pi)?.height ?: 0
                            if (tab?.incognito != true) {
                                tab?.url?.let { u ->
                                    SiteQualityPrefs.setForHost(ctx, u, pickedH)
                                    s.siteQualityVersion++
                                }
                            }
                            if (!(pq.kind == "dom" && id == "auto")) {
                                startSwitching()                                // buffer screen in the same frame as the tap
                                s.pipCommand("setQuality('" + id.filter { it.isLetterOrDigit() } + "')")
                                player.beginSwitch()                            // progress bar stays put while the picture changes
                            }
                            pageQ = PageQualities(pq.ids, pq.choices, pi, pq.extra, pq.kind) // shown at once, the next poll confirms
                        }
                    }
                } else {
                    val c = fallbackRows.getOrNull(i)
                    val t = s.tabs.getOrNull(s.current)
                    if (c != null && t != null) {
                        if (!t.incognito) {
                            SiteQualityPrefs.setForHost(ctx, t.url, if (c.height > 0) DeviceCaps.tier(c) else 0)
                            s.siteQualityVersion++
                        }
                        // Last resort only (this video cannot be switched inside the page): the separate full player.
                        // HLS ladder: play that variant; engine list: full player resolves the page at that height
                        val openFull = {
                            if (usingHls) s.openVariantPlayer(ctx, t, c.video) else s.openAdvancedPlayer(ctx, t, c.height)
                        }
                        if (c.video.isBlank() || c.video.startsWith("blob:")) {
                            openFull()
                        } else {
                            // Normal path: the page's own video switches to that rendition IN PLACE and continues at
                            // the same position - the player stays exactly where it is, only the quality changes.
                            pickedIdx = i
                            startSwitching()
                            player.beginSwitch()
                            s.switchPageSource(c.video, c.height) { r ->
                                if (r == "start") {
                                    scope.launch {
                                        var state = ""
                                        var n = 0
                                        while (n < 34 && state != "ok" && state != "fail") {
                                            delay(400)
                                            s.pageSourceState { state = it }
                                            n++
                                        }
                                        if (state != "ok") {
                                            switching = false
                                            pickedIdx = null
                                            s.notify("Couldn't change quality here, kept the current one")
                                        }
                                    }
                                } else {
                                    switching = false
                                    pickedIdx = null
                                    openFull()
                                }
                            }
                        }
                    }
                }
            },
            onRetry = {},
            onClose = { s.exitInlinePlayer() },
            onOpenInBrowser = { s.exitInlinePlayer(allowReturnToHub = false) },
            onPip = {
                if (s.inlineReturnToHub) {
                    s.exitInlinePlayer(allowReturnToHub = true)
                } else if (!s.enterBrowserPip() && s.backgroundPlay) {
                    s.notify("Picture-in-picture is not available here")
                }
            },
            onDownload = { s.downloadPlayingPage() },
            overlay = true,
            isPrivate = tab?.incognito == true,
            extSubCues = loadedSubCues,
            extSubName = loadedSubName,
            onClearExtSub = {
                subFetchSeq++
                ytCapSyncLockUntil = android.os.SystemClock.uptimeMillis() + 3_000L
                ytWebCapOn = false
                selectedSubId = ""
                selectedSubKey = ""
                loadedSubCues = emptyList()
                loadedSubName = ""
                subLoading = false
                player.liveCaptionLines.value = emptyList()
                s.pipCommand("setCaption('')")
            },
            externalSubTracks = mergedSubs,
            externalSubIndex = if (selectedSubId.isEmpty()) -1 else {
                mergedSubs.indexOfFirst { it.id == selectedSubId }
                    .takeIf { it >= 0 }
                    ?: mergedSubs.indexOfFirst { canonicalSubKey(it) == selectedSubKey }
            },
            externalSubLoading = subLoading,
            liveCaptionLines = if (loadedSubCues.isEmpty() && selectedSubId.isNotEmpty()) player.liveCaptionLines.value else emptyList(),
            onSelectExternalSub = { idx ->
                val pick = mergedSubs.getOrNull(idx)
                subFetchSeq++
                val mySeq = subFetchSeq
                ytCapSyncLockUntil = android.os.SystemClock.uptimeMillis() + 3_000L
                if (pick == null) {
                    ytWebCapOn = false
                    selectedSubId = ""
                    selectedSubKey = ""
                    loadedSubCues = emptyList()
                    loadedSubName = ""
                    subLoading = false
                    player.liveCaptionLines.value = emptyList()
                    s.pipCommand("setCaption('')")
                } else {
                    selectedSubId = pick.id
                    selectedSubKey = canonicalSubKey(pick)
                    loadedSubName = pick.label
                    loadedSubCues = emptyList()
                    val curT = s.tabs.getOrNull(s.current)
                    val curPage = listFor.ifBlank { curT?.url.orEmpty() }
                    val ytVid = YtThumb.idOf(curPage) ?: YtThumb.idOf(pick.url)
                    if (!ytVid.isNullOrBlank()) {
                        // 1. ALWAYS sync YouTube's web player CC icon & live caption track immediately!
                        ytWebCapOn = true
                        ytWebCapLang = pick.lang
                        ytWebCapAuto = pick.isAuto
                        val safeLang = pick.lang.replace("'", "")
                        if (safeLang.isNotEmpty()) {
                            s.pipCommand("syncYtCaption('$safeLang',${pick.isAuto})")
                        } else {
                            s.pipCommand("setCaption('${pick.id.replace("'", "")}')")
                        }
                        // 2. Check if we already intercepted this language's signed payload from YouTube!
                        val cachedRaw = curT?.let { tNow ->
                            val baseL = selectedSubKey.substringBefore('|')
                            synchronized(tNow.ytSubPayloads) {
                                tNow.ytSubPayloads[selectedSubKey]
                                    ?: tNow.ytSubPayloads["$baseL|1"]
                                    ?: tNow.ytSubPayloads["$baseL|0"]
                            }
                        }
                        if (!cachedRaw.isNullOrBlank()) {
                            subLoading = false
                            Thread {
                                val parsed = Subtitles.parse(cachedRaw)
                                if (parsed.isNotEmpty()) {
                                    act?.runOnUiThread {
                                        if (subFetchSeq == mySeq) loadedSubCues = parsed
                                    }
                                }
                            }.start()
                        } else {
                            subLoading = false
                            if (pick.url.startsWith("http", true)) {
                                s.fetchCaptionViaPage(pick.url) { rawText ->
                                    if (subFetchSeq != mySeq || rawText.isBlank()) return@fetchCaptionViaPage
                                    Thread {
                                        val pageCues = Subtitles.parse(rawText)
                                        if (pageCues.isNotEmpty()) {
                                            act?.runOnUiThread {
                                                if (subFetchSeq == mySeq && loadedSubCues.isEmpty()) loadedSubCues = pageCues
                                            }
                                        }
                                    }.start()
                                }
                            }
                            Thread {
                                val ytCues = Subtitles.fetchYoutubeCues(ytVid, pick.lang, pick.isAuto)
                                if (ytCues.isNotEmpty()) {
                                    act?.runOnUiThread {
                                        if (subFetchSeq == mySeq && loadedSubCues.isEmpty()) loadedSubCues = ytCues
                                    }
                                }
                            }.start()
                        }
                    } else if (pick.url.startsWith("http", true)) {
                        s.pipCommand("setCaption('')")
                        player.liveCaptionLines.value = emptyList()
                        subLoading = true
                        val uaStr = curT?.web?.settings?.userAgentString
                        val refStr = curT?.let { synchronized(it.subUrls) { it.subUrls[pick.url] } } ?: curT?.url
                        val ckStr = if (curT?.incognito == true) null else siteCookie(pick.url)
                        Thread {
                            val cues = Subtitles.fetchRemote(pick.url, uaStr, refStr, ckStr)
                            act?.runOnUiThread {
                                if (subFetchSeq != mySeq) return@runOnUiThread
                                if (cues.isNotEmpty()) {
                                    subLoading = false
                                    loadedSubCues = cues
                                    return@runOnUiThread
                                }
                                s.fetchCaptionViaPage(pick.url) { rawText ->
                                    if (subFetchSeq != mySeq) return@fetchCaptionViaPage
                                    if (rawText.isNotBlank()) {
                                        Thread {
                                            val pageCues = Subtitles.parse(rawText)
                                            act?.runOnUiThread {
                                                if (subFetchSeq != mySeq) return@runOnUiThread
                                                subLoading = false
                                                if (pageCues.isNotEmpty()) {
                                                    loadedSubCues = pageCues
                                                } else if (pick.source == "dom" || pick.source == "jw" || pick.source == "hls") {
                                                    loadedSubCues = emptyList()
                                                    s.pipCommand("setCaption('${pick.id.replace("'", "")}')")
                                                } else {
                                                    selectedSubId = ""
                                                    selectedSubKey = ""
                                                    loadedSubName = ""
                                                    s.notify("Couldn't load captions for this track")
                                                }
                                            }
                                        }.start()
                                    } else {
                                        subLoading = false
                                        if (pick.source == "dom" || pick.source == "jw" || pick.source == "hls") {
                                            loadedSubCues = emptyList()
                                            s.pipCommand("setCaption('${pick.id.replace("'", "")}')")
                                        } else {
                                            selectedSubId = ""
                                            selectedSubKey = ""
                                            loadedSubName = ""
                                            s.notify("Couldn't load captions for this track")
                                        }
                                    }
                                }
                            }
                        }.start()
                    } else {
                        loadedSubCues = emptyList()
                        subLoading = false
                        val safeId = pick.id.replace("'", "")
                        s.pipCommand("setCaption('$safeId')")
                    }
                }
            },
            externalAudioTracks = ytAudioTracks,
            externalAudioIndex = ytAudioIdx,
            onSelectExternalAudio = { idx ->
                if (idx != ytAudioIdx) {
                    ytAudioIdx = idx
                    ytAudioLockUntil = android.os.SystemClock.uptimeMillis() + 3_200L
                    player.beginSwitch()
                    s.pipCommand("setAudioTrack($idx)")
                }
            },
            sponsorBlockEnabled = s.sponsorBlock,
            externalSkipEvent = s.inlineSkipEvent,
            topLeftPip = s.inlineReturnToHub && s.effectiveAutoPip,
            onFit = { index, zoom ->
                val mode = when (index) { 1 -> "cover"; 2 -> "fill"; else -> "contain" }
                s.pipCommand("fit('" + mode + "'," + String.format(java.util.Locale.US, "%.2f", zoom) + ")")
            }
        )
        }
    }
}
