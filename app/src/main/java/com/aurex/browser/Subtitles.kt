package com.aurex.browser

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.Color
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.net.URI

/**
 * Universal Subtitle & Caption Engine for both local PlayerActivity and online InlinePlayer:
 *  - Parses SRT, WebVTT, YouTube JSON3, YouTube TimedText XML (`srv1` / `srv3` / `ttml`), and ASS/SSA dialogues.
 *  - Parses HLS Master `#EXT-X-MEDIA:TYPE=SUBTITLES` manifests AND segmented HLS `.m3u8` WebVTT playlists.
 *  - Fetches remote caption tracks cleanly via [AurexHttp.shared] with `Origin` + `Referer` headers
 *    (zero cookie replay on hands-off social domains).
 *  - Auto-discovers local sidecar `.srt` / `.vtt` / `.ass` files next to local videos.
 *  - Deduplicates rolling auto-generated caption lines cleanly and persists subtitle style settings.
 */
object Subtitles {
    data class Cue(
        val startMs: Long,
        val endMs: Long,
        val text: String
    )

    data class SubtitleOption(
        val id: String,
        val label: String,
        val lang: String = "",
        val url: String = "",
        val isAuto: Boolean = false,
        val source: String = ""
    )

    private val TIME_LINE_RX = Regex(
        """^\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{1,3})\s*-->\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{1,3})"""
    )
    private val HTML_TAG_RX = Regex("""<[^>]+>""")
    private val ASS_TAG_RX = Regex("""\{\\[^}]+\}""")
    private val XML_TEXT_RX = Regex("""<text\b([^>]*)>([\s\S]*?)</text>""", RegexOption.IGNORE_CASE)
    private val XML_P_RX = Regex("""<p\b([^>]*)>([\s\S]*?)</p>""", RegexOption.IGNORE_CASE)
    private val ATTR_START_RX = Regex("""\bstart\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val ATTR_DUR_RX = Regex("""\bdur\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val ATTR_T_RX = Regex("""\bt\s*=\s*["'](\d+)["']""", RegexOption.IGNORE_CASE)
    private val ATTR_D_RX = Regex("""\bd\s*=\s*["'](\d+)["']""", RegexOption.IGNORE_CASE)
    private val ATTR_BEGIN_RX = Regex("""\bbegin\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val ATTR_END_RX = Regex("""\bend\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val SUB_LANG_STEM_RX = Regex("""(?:^|[._-])(en|hi|es|fr|de|pt|ru|ja|ko|zh|ar|it|tr|id|vi|th|pl|nl|uk|eng|hin|spa|fra|deu|por|rus|jpn|kor)(?:[._-]|${'$'})""", RegexOption.IGNORE_CASE)
    private val YT_FMT_RX = Regex("""[&?]fmt=[^&]*""")
    private val TTML_CLOCK_RX = Regex("""^(?:(\d{1,2}):)?(\d{2}):(\d{2})(?:[.,](\d{1,3}))?${'$'}""")
    private val ASS_DIALOGUE_RX = Regex("""^Dialogue:\s*\d+,(\d+:\d{2}:\d{2}\.\d{2}),(\d+:\d{2}:\d{2}\.\d{2}),[^,]*,[^,]*,\d*,\d*,\d*,[^,]*,(.*)$""")
    private val MULTI_SPACE_RX = Regex("""[ \t]{2,}""")
    private val NUM_ENTITY_DEC_RX = Regex("""&#(\d{2,5});""")
    private val NUM_ENTITY_HEX_RX = Regex("""&#x([0-9a-fA-F]{2,4});""")
    private val SUB_URL_EXT_RX = Regex("""\.(vtt|webvtt|srt|ttml|dfxp|ass|ssa)(\?|#|${'$'})""", RegexOption.IGNORE_CASE)
    private val SUB_URL_HINT_RX = Regex("""(/api/timedtext|[?&](?:fmt|format)=(?:vtt|srt|srv3|json3|ttml)\b|/(?:subtitles?|captions?)/[^?#]+\.(?:vtt|srt|txt|xml|m3u8))""", RegexOption.IGNORE_CASE)
    private val SUB_JUNK_RX = Regex("""(thumb|thumbs|sprite|sprites|storyboard|storyboards|preview|previews|bif|mosaic|trickplay|scrub|seek_preview|hover|timeline_thumb|chapters)""", RegexOption.IGNORE_CASE)
    private val HLS_ATTR_RX = Regex("""([A-Z0-9-]+)=("([^"]*)"|([^,]*))""")

    /** True when [url] looks like a real caption/subtitle track (and NOT a video scrub thumbnail storyboard VTT). */
    fun isLikelySubtitleUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
        if (SUB_JUNK_RX.containsMatchIn(url)) return false
        return SUB_URL_EXT_RX.containsMatchIn(url) || SUB_URL_HINT_RX.containsMatchIn(url)
    }

    /** Human-readable display name for a language tag (`en` -> `English`, `hi` -> `Hindi`). */
    fun languageName(code: String?, fallback: String = ""): String {
        val raw = code.orEmpty().trim()
        if (raw.isEmpty()) return fallback.ifBlank { "Subtitles" }
        val base = raw.replace('_', '-').substringBefore('-').lowercase(java.util.Locale.US)
        val loc = java.util.Locale.forLanguageTag(raw.replace('_', '-'))
        val disp = loc.getDisplayLanguage(java.util.Locale.ENGLISH)
            .takeIf { it.isNotBlank() && !it.equals(raw, true) && !it.equals(base, true) }
        return disp ?: fallback.ifBlank { raw.uppercase(java.util.Locale.US) }
    }

    /** Infers a readable caption label from a sniffed `.vtt` / `.srt` / timedtext URL. */
    fun labelFromUrl(url: String, index: Int): String {
        val parsedUri = runCatching { Uri.parse(url) }.getOrNull()
        val qLang = parsedUri?.getQueryParameter("tlang")?.takeIf { it.isNotBlank() }
            ?: parsedUri?.getQueryParameter("lang")?.takeIf { it.isNotBlank() }
            ?: parsedUri?.getQueryParameter("language")?.takeIf { it.isNotBlank() }
        if (!qLang.isNullOrBlank()) {
            val isAuto = parsedUri?.getQueryParameter("kind").equals("asr", true)
            val nm = languageName(qLang)
            return if (isAuto) "$nm (Auto)" else nm
        }
        val path = parsedUri?.lastPathSegment.orEmpty()
        val stem = path.substringBeforeLast('.').trim()
        val langMatch = SUB_LANG_STEM_RX.find(stem)
        if (langMatch != null) return languageName(langMatch.groupValues[1])
        val clean = stem.replace('_', ' ').replace('-', ' ').trim()
        if (clean.length in 2..22 && clean.any { it.isLetter() } && !clean.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
            return clean.replaceFirstChar { it.uppercaseChar() }
        }
        return if (index <= 0) "Captions" else "Captions ${index + 1}"
    }

    /** Auto-discovers sidecar `.srt` / `.vtt` / `.ass` subtitle files in the same folder as a local video. */
    fun findLocalSidecars(videoUri: String): List<SubtitleOption> {
        if (videoUri.isBlank()) return emptyList()
        val path = when {
            videoUri.startsWith("file://", true) -> runCatching { Uri.parse(videoUri).path }.getOrNull()
            videoUri.startsWith("/") -> videoUri
            else -> null
        } ?: return emptyList()
        val vidFile = File(path)
        val dir = vidFile.parentFile ?: return emptyList()
        if (!dir.isDirectory) return emptyList()
        val base = vidFile.nameWithoutExtension
        if (base.isBlank()) return emptyList()
        val exts = setOf("srt", "vtt", "ass", "ssa")
        val matches = dir.listFiles()?.filter { f ->
            f.isFile && f.extension.lowercase() in exts &&
                (f.nameWithoutExtension.equals(base, ignoreCase = true) ||
                    f.nameWithoutExtension.startsWith("$base.", ignoreCase = true) ||
                    f.nameWithoutExtension.startsWith("${base}_", ignoreCase = true) ||
                    f.nameWithoutExtension.startsWith("$base-", ignoreCase = true))
        }?.sortedBy { it.name.lowercase() } ?: return emptyList()
        return matches.mapIndexed { idx, f ->
            val suffix = f.nameWithoutExtension.drop(base.length).trimStart('.', '_', '-')
            val label = if (suffix.isBlank()) "Subtitles (${f.extension.uppercase()})"
                        else languageName(suffix, suffix.replaceFirstChar { it.uppercaseChar() })
            SubtitleOption(
                id = "local:$idx",
                label = label,
                lang = suffix,
                url = Uri.fromFile(f).toString(),
                isAuto = false,
                source = "local"
            )
        }
    }

    fun parseUri(ctx: Context, uri: Uri): Pair<String, List<Cue>>? {
        val name = queryName(ctx, uri).ifBlank { uri.lastPathSegment?.substringAfterLast('/') ?: "Subtitles" }
        val text = runCatching {
            if (uri.scheme.equals("file", true)) {
                val f = File(uri.path.orEmpty())
                if (!f.isFile || f.length() > 4 * 1024 * 1024L) return null
                decodeBytes(f.readBytes())
            } else {
                ctx.contentResolver.openInputStream(uri)?.use { ins ->
                    val maxBytes = 4 * 1024 * 1024
                    val buf = ByteArray(16 * 1024)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (total < maxBytes) {
                        val r = ins.read(buf)
                        if (r <= 0) break
                        val take = minOf(r, maxBytes - total)
                        out.write(buf, 0, take)
                        total += take
                    }
                    decodeBytes(out.toByteArray())
                }
            }
        }.getOrNull() ?: return null
        return name to parse(text)
    }

    private fun resolveRelative(baseUrl: String, rel: String): String {
        val r = rel.trim()
        if (r.startsWith("http://", true) || r.startsWith("https://", true)) return r
        return runCatching { URI(baseUrl).resolve(r).toString() }.getOrDefault(r)
    }

    private fun originOf(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return runCatching {
            val u = URI(url)
            val s = u.scheme ?: return@runCatching null
            val h = u.host ?: return@runCatching null
            if (u.port > 0) "$s://$h:${u.port}" else "$s://$h"
        }.getOrNull()
    }

    private fun fetchText(url: String, ua: String?, referer: String?, cookie: String?, maxBytes: Int = 4 * 1024 * 1024): String? {
        if (url.isBlank() || (!url.startsWith("http://", true) && !url.startsWith("https://", true))) return null
        val safeCookie = if (isNoCookieReplayHost(url)) null else cookie
        return runCatching {
            val rb = Request.Builder()
                .url(url)
                .header("User-Agent", ua?.takeIf { it.isNotBlank() }
                    ?: "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36")
                .header("Accept", "text/vtt,application/x-subrip,application/json,application/xml,text/xml,application/vnd.apple.mpegurl,text/plain,*/*;q=0.8")
            if (!referer.isNullOrBlank()) {
                rb.header("Referer", referer)
                originOf(referer)?.let { rb.header("Origin", it) }
            }
            if (!safeCookie.isNullOrBlank()) rb.header("Cookie", safeCookie)
            AurexHttp.shared.newCall(rb.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body ?: return@use null
                if (body.contentLength() > maxBytes.toLong()) return@use null
                val bytes = body.bytes()
                if (bytes.isEmpty() || bytes.size > maxBytes) return@use null
                decodeBytes(bytes)
            }
        }.getOrNull()
    }


    // ── YouTube Direct Innertube Caption Engine (PO-token-free ANDROID/IOS/TV fallback) ──
    private class YtTrackCacheEntry(val atMs: Long, val tracks: List<SubtitleOption>)
    private val ytTrackCache = java.util.concurrent.ConcurrentHashMap<String, YtTrackCacheEntry>()
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private fun innertubeClients(): List<Triple<String, String, String>> = listOf(
        // ANDROID client returns direct PO-token-free timedtext URLs across watch, shorts & live!
        Triple("ANDROID", "20.10.38", "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip"),
        Triple("IOS", "20.10.4", "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"),
        Triple("TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0", "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version")
    )

    /**
     * Fetches ALL manual + auto-generated caption tracks for a YouTube [videoId] directly via YouTube's
     * mobile Innertube `/youtubei/v1/player` API (~250ms, works on m.youtube.com SPA & standalone PlayerActivity,
     * and returns working caption URLs without browser PO-token blank 200 OK failures!).
     */
    fun fetchYoutubeTracks(videoId: String?, forceRefresh: Boolean = false): List<SubtitleOption> {
        val vid = videoId?.trim().orEmpty()
        if (vid.length != 11) return emptyList()
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            ytTrackCache[vid]?.let { cached ->
                if (now - cached.atMs < 10L * 60_000L) return cached.tracks
            }
        }
        val devLang = java.util.Locale.getDefault().language.lowercase(java.util.Locale.US)
        for ((cName, cVer, cUa) in innertubeClients()) {
            val tracks = runCatching {
                val clientObj = JSONObject()
                    .put("clientName", cName)
                    .put("clientVersion", cVer)
                    .put("hl", devLang.ifBlank { "en" })
                    .put("gl", java.util.Locale.getDefault().country.ifBlank { "US" })
                if (cName == "ANDROID") clientObj.put("androidSdkVersion", 35)
                val bodyJson = JSONObject()
                    .put("videoId", vid)
                    .put("context", JSONObject().put("client", clientObj))
                    .toString()
                val req = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .post(bodyJson.toRequestBody(JSON_MEDIA))
                    .header("User-Agent", cUa)
                    .header("Content-Type", "application/json")
                    .header("Origin", "https://www.youtube.com")
                    .header("Referer", "https://www.youtube.com/watch?v=$vid")
                    .build()
                AurexHttp.shared.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList()
                    val txt = resp.body?.string().orEmpty()
                    if (txt.isEmpty()) return@use emptyList()
                    val root = JSONObject(txt)
                    val ct = root.optJSONObject("captions")
                        ?.optJSONObject("playerCaptionsTracklistRenderer")
                        ?.optJSONArray("captionTracks")
                        ?: return@use emptyList()
                    val out = ArrayList<SubtitleOption>(ct.length())
                    val seen = HashSet<String>()
                    for (i in 0 until ct.length()) {
                        val t = ct.optJSONObject(i) ?: continue
                        val rawUrl = t.optString("baseUrl").trim()
                        if (rawUrl.isEmpty() || !rawUrl.startsWith("http", true)) continue
                        val lang = t.optString("languageCode").trim()
                        val isAuto = t.optString("kind").equals("asr", ignoreCase = true)
                        val nameObj = t.optJSONObject("name")
                        val rawName = nameObj?.optString("simpleText")?.takeIf { it.isNotBlank() }
                            ?: nameObj?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")?.takeIf { it.isNotBlank() }
                            ?: languageName(lang)
                        val label = if (isAuto && !rawName.contains("auto", true)) "$rawName (Auto)" else rawName
                        val baseLang = lang.replace('_', '-').substringBefore('-').lowercase(java.util.Locale.US)
                        val dedupKey = "$baseLang|${if (isAuto) 1 else 0}"
                        if (!seen.add(dedupKey)) continue
                        out.add(
                            SubtitleOption(
                                id = "ytit_${if (isAuto) "a" else "m"}_${lang.ifBlank { i.toString() }}",
                                label = label,
                                lang = lang,
                                url = rawUrl,
                                isAuto = isAuto,
                                source = "yt_innertube"
                            )
                        )
                    }
                    out.sortWith(
                        compareBy<SubtitleOption>(
                            { if (it.isAuto) 1 else 0 },
                            {
                                val b = it.lang.replace('_', '-').substringBefore('-').lowercase(java.util.Locale.US)
                                when (b) {
                                    devLang -> 0
                                    "en" -> 1
                                    "hi" -> 2
                                    else -> 3
                                }
                            },
                            { it.label.lowercase(java.util.Locale.US) }
                        )
                    )
                    out
                }
            }.getOrDefault(emptyList())
            if (tracks.isNotEmpty()) {
                if (ytTrackCache.size > 32) ytTrackCache.clear()
                ytTrackCache[vid] = YtTrackCacheEntry(now, tracks)
                return tracks
            }
        }
        return emptyList()
    }

    /** Fresh Innertube lookup + cue fetch for a YouTube video & language (rescue fallback if a timedtext URL expired/blanked). */
    fun fetchYoutubeCues(videoId: String?, lang: String, isAuto: Boolean): List<Cue> {
        val vid = videoId?.trim().orEmpty()
        if (vid.length != 11) return emptyList()
        val tracks = fetchYoutubeTracks(vid, forceRefresh = true)
        if (tracks.isEmpty()) return emptyList()
        val wantBase = lang.replace('_', '-').substringBefore('-').lowercase(java.util.Locale.US)
        val match = tracks.firstOrNull {
            it.lang.equals(lang, true) && it.isAuto == isAuto
        } ?: tracks.firstOrNull {
            it.lang.replace('_', '-').substringBefore('-').lowercase(java.util.Locale.US) == wantBase && it.isAuto == isAuto
        } ?: tracks.firstOrNull {
            it.lang.replace('_', '-').substringBefore('-').lowercase(java.util.Locale.US) == wantBase
        } ?: tracks.firstOrNull() ?: return emptyList()
        return fetchRemote(match.url, "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip", "https://www.youtube.com/watch?v=$vid", null)
    }

    /**
     * Parses `#EXT-X-MEDIA:TYPE=SUBTITLES` tracks from an HLS master `.m3u8` playlist (works across Pornhub,
     * xHamster, XVideos, Vimeo, anime/movie hosts, Mux, Cloudflare Stream, BunnyCDN, JW Player, etc.).
     */
    fun parseHlsSubtitles(masterUrl: String, ua: String?, referer: String?, cookie: String?): List<SubtitleOption> {
        val text = fetchText(masterUrl, ua, referer, cookie, maxBytes = 1024 * 1024) ?: return emptyList()
        if (!text.contains("#EXT-X-MEDIA", ignoreCase = true)) return emptyList()
        val out = ArrayList<SubtitleOption>()
        val seen = HashSet<String>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("#EXT-X-MEDIA:", ignoreCase = true)) continue
            val attrs = HashMap<String, String>()
            for (m in HLS_ATTR_RX.findAll(line.substringAfter(':'))) {
                val k = m.groupValues[1].uppercase(java.util.Locale.US)
                val v = m.groupValues[3].ifEmpty { m.groupValues[4] }
                attrs[k] = v
            }
            if (!attrs["TYPE"].equals("SUBTITLES", ignoreCase = true)) continue
            val uriAttr = attrs["URI"]?.trim().orEmpty()
            if (uriAttr.isEmpty()) continue
            val absUri = resolveRelative(masterUrl, uriAttr)
            if (SUB_JUNK_RX.containsMatchIn(absUri)) continue
            if (!seen.add(absUri)) continue
            val lang = attrs["LANGUAGE"].orEmpty().trim()
            val name = attrs["NAME"].orEmpty().trim().ifBlank { languageName(lang, labelFromUrl(absUri, out.size)) }
            out.add(
                SubtitleOption(
                    id = "hlsm:${out.size}",
                    label = name,
                    lang = lang,
                    url = absUri,
                    isAuto = false,
                    source = "hls_master"
                )
            )
        }
        return out
    }

    /**
     * Downloads & parses a remote `.vtt` / `.srt` / YouTube timedtext (`vtt`/`json3`/`srv3`) / HLS `.m3u8` subtitle track
     * off the main thread. Also reads `file://` local sidecar files cleanly.
     */
    fun fetchRemote(url: String, ua: String?, referer: String?, cookie: String?): List<Cue> {
        if (url.isBlank()) return emptyList()
        if (url.startsWith("file://", true)) {
            val f = File(runCatching { Uri.parse(url).path.orEmpty() }.getOrDefault(""))
            if (!f.isFile || f.length() > 4 * 1024 * 1024L) return emptyList()
            return runCatching { parse(decodeBytes(f.readBytes())) }.getOrDefault(emptyList())
        }
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return emptyList()
        val tryUrls = if (url.contains("youtube.com/api/timedtext", true)) {
            val base = url.replace(YT_FMT_RX, "")
            val sep = if (base.contains('?')) "&" else "?"
            listOf("${base}${sep}fmt=json3", "${base}${sep}fmt=vtt", "${base}${sep}fmt=srv3", url).distinct()
        } else {
            listOf(url)
        }
        for (u in tryUrls) {
            val body = fetchText(u, ua, referer, cookie) ?: continue
            val trimmed = body.trimStart()
            if (trimmed.isEmpty()) continue
            // Segmented HLS subtitle playlist (.m3u8 containing .vtt chunks!)
            if (trimmed.startsWith("#EXTM3U", ignoreCase = true)) {
                val segCues = fetchHlsSubtitlePlaylist(u, body, ua, referer, cookie)
                if (segCues.isNotEmpty()) return segCues
                continue
            }
            val cues = parse(body)
            if (cues.isNotEmpty()) return cues
        }
        return emptyList()
    }

    /** Fetches & merges segmented `.vtt` chunks from an HLS subtitle `.m3u8` playlist (capped cleanly for speed). */
    private fun fetchHlsSubtitlePlaylist(
        playlistUrl: String,
        body: String,
        ua: String?,
        referer: String?,
        cookie: String?
    ): List<Cue> {
        val segUrls = ArrayList<String>()
        for (raw in body.lineSequence()) {
            val l = raw.trim()
            if (l.isEmpty() || l.startsWith("#")) continue
            val abs = resolveRelative(playlistUrl, l)
            if (abs.startsWith("http://", true) || abs.startsWith("https://", true)) {
                segUrls.add(abs)
            }
            if (segUrls.size >= 140) break
        }
        if (segUrls.isEmpty()) return emptyList()
        val merged = ArrayList<Cue>(segUrls.size * 4)
        val seen = HashSet<String>()
        val deadlineMs = System.currentTimeMillis() + 9_000L
        for (su in segUrls) {
            if (System.currentTimeMillis() > deadlineMs && merged.isNotEmpty()) break
            val segTxt = fetchText(su, ua, referer ?: playlistUrl, cookie, maxBytes = 512 * 1024) ?: continue
            val segCues = parse(segTxt)
            for (c in segCues) {
                val k = "${c.startMs}|${c.endMs}|${c.text}"
                if (seen.add(k)) merged.add(c)
            }
        }
        merged.sortBy { it.startMs }
        return merged
    }

    private fun decodeBytes(bytes: ByteArray): String {
        val charset = when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE
            else -> Charsets.UTF_8
        }
        return String(bytes, charset)
    }

    private fun queryName(ctx: Context, uri: Uri): String = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0).orEmpty() else ""
        }.orEmpty()
    }.getOrDefault("")

    fun parse(raw: String): List<Cue> {
        val clean = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val trimmed = clean.trimStart()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.startsWith("{") && trimmed.contains("\"events\"")) {
            val jCues = parseJson3(trimmed)
            if (jCues.isNotEmpty()) return jCues
        }
        if (trimmed.startsWith("<?xml", true) || trimmed.startsWith("<transcript", true) ||
            trimmed.startsWith("<timedtext", true) || trimmed.startsWith("<tt", true)
        ) {
            val xmlCues = parseXmlTimedText(clean)
            if (xmlCues.isNotEmpty()) return xmlCues
        }
        if (clean.contains("[Events]", true) && clean.contains("Dialogue:", true)) {
            val assCues = parseAss(clean)
            if (assCues.isNotEmpty()) return assCues
        }
        val lines = clean.split('\n')
        val out = ArrayList<Cue>(lines.size / 4)
        var i = 0
        while (i < lines.size) {
            val l = lines[i].trim()
            if (l.isEmpty() || l.startsWith("WEBVTT", true) || l.startsWith("NOTE", true) ||
                l.startsWith("STYLE", true) || l.startsWith("REGION", true) || l.startsWith("X-TIMESTAMP-MAP", true)
            ) {
                if (l.startsWith("NOTE", true) || l.startsWith("STYLE", true) || l.startsWith("REGION", true)) {
                    while (i < lines.size && lines[i].isNotBlank()) i++
                }
                i++
                continue
            }
            val m = TIME_LINE_RX.find(l)
            if (m == null) {
                i++
                continue
            }
            val startMs = toMs(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4])
            val endMs = toMs(m.groupValues[5], m.groupValues[6], m.groupValues[7], m.groupValues[8])
            i++
            val textBuf = StringBuilder()
            while (i < lines.size && lines[i].isNotBlank()) {
                val stripped = cleanLine(lines[i])
                if (stripped.isNotEmpty()) {
                    if (textBuf.isNotEmpty()) textBuf.append('\n')
                    textBuf.append(stripped)
                }
                i++
            }
            if (textBuf.isNotEmpty() && endMs > startMs) {
                out.add(Cue(startMs, endMs, textBuf.toString()))
            }
        }
        return normalizeCues(out)
    }

    /** Parses YouTube's native `fmt=json3` caption payload cleanly (skips append stubs & clamps overlap). */
    private fun parseJson3(json: String): List<Cue> {
        val raw = ArrayList<Cue>(64)
        runCatching {
            val root = JSONObject(json)
            val events = root.optJSONArray("events") ?: return@runCatching
            for (i in 0 until events.length()) {
                val ev = events.optJSONObject(i) ?: continue
                val startMs = ev.optLong("tStartMs", -1L)
                if (startMs < 0L) continue
                val durMs = ev.optLong("dDurationMs", 2800L).coerceIn(350L, 12_000L)
                val segs = ev.optJSONArray("segs") ?: continue
                val sb = StringBuilder()
                for (j in 0 until segs.length()) {
                    val u = segs.optJSONObject(j)?.optString("utf8").orEmpty()
                    if (u.isNotEmpty()) sb.append(u)
                }
                val text = sb.toString().split('\n').map { cleanLine(it) }.filter { it.isNotEmpty() }.joinToString("\n")
                if (text.isNotEmpty()) raw.add(Cue(startMs, startMs + durMs, text))
            }
        }
        return normalizeCues(raw)
    }

    /** Cleans rolling/overlapping auto-caption cues (YouTube ASR & rolling WebVTT) so captions stay crisp (1-2 lines). */
    private fun normalizeCues(input: List<Cue>): List<Cue> {
        if (input.size <= 1) return input
        val sorted = input.sortedBy { it.startMs }
        val out = ArrayList<Cue>(sorted.size)
        for (i in sorted.indices) {
            val cur = sorted[i]
            val nextStart = sorted.getOrNull(i + 1)?.startMs
            val clampedEnd = if (nextStart != null && nextStart > cur.startMs + 250L && cur.endMs > nextStart + 180L) {
                nextStart - 20L
            } else cur.endMs
            if (clampedEnd <= cur.startMs) continue
            val prev = out.lastOrNull()
            if (prev != null && prev.text.equals(cur.text, ignoreCase = true) && cur.startMs <= prev.endMs + 250L) {
                out[out.lastIndex] = prev.copy(endMs = maxOf(prev.endMs, clampedEnd))
            } else {
                out.add(cur.copy(endMs = clampedEnd))
            }
        }
        return out
    }

    private fun parseXmlTimedText(xml: String): List<Cue> {
        val out = ArrayList<Cue>(64)
        for (m in XML_TEXT_RX.findAll(xml)) {
            val attrs = m.groupValues[1]
            val startSec = ATTR_START_RX.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val durSec = ATTR_DUR_RX.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: 2.5
            val txt = cleanLine(m.groupValues[2].replace("<br/>", "\n", true).replace("<br>", "\n", true))
            val startMs = (startSec * 1000.0).toLong().coerceAtLeast(0L)
            val endMs = startMs + (durSec * 1000.0).toLong().coerceAtLeast(300L)
            if (txt.isNotEmpty()) out.add(Cue(startMs, endMs, txt))
        }
        if (out.isEmpty()) {
            for (m in XML_P_RX.findAll(xml)) {
                val attrs = m.groupValues[1]
                val body = m.groupValues[2].replace("<br/>", "\n", true).replace("<br>", "\n", true)
                val tMs = ATTR_T_RX.find(attrs)?.groupValues?.get(1)?.toLongOrNull()
                val dMs = ATTR_D_RX.find(attrs)?.groupValues?.get(1)?.toLongOrNull()
                val startMs: Long
                val endMs: Long
                if (tMs != null) {
                    startMs = tMs
                    endMs = tMs + (dMs ?: 2500L).coerceAtLeast(250L)
                } else {
                    val b = parseTtmlClock(ATTR_BEGIN_RX.find(attrs)?.groupValues?.get(1)) ?: continue
                    val e = parseTtmlClock(ATTR_END_RX.find(attrs)?.groupValues?.get(1)) ?: (b + 2500L)
                    startMs = b
                    endMs = e.coerceAtLeast(b + 250L)
                }
                val txt = cleanLine(body)
                if (txt.isNotEmpty()) out.add(Cue(startMs, endMs, txt))
            }
        }
        out.sortBy { it.startMs }
        return out
    }

    private fun parseTtmlClock(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val s = raw.trim()
        if (s.endsWith("s", true) && !s.endsWith("ms", true)) {
            return s.dropLast(1).toDoubleOrNull()?.let { (it * 1000.0).toLong() }
        }
        if (s.endsWith("ms", true)) return s.dropLast(2).toDoubleOrNull()?.toLong()
        val m = TTML_CLOCK_RX.find(s) ?: return null
        return toMs(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4].ifEmpty { "0" })
    }

    private fun parseAss(raw: String): List<Cue> {
        val out = ArrayList<Cue>(64)
        for (line in raw.split('\n')) {
            val m = ASS_DIALOGUE_RX.find(line.trim()) ?: continue
            val s = parseTtmlClock(m.groupValues[1]) ?: continue
            val e = parseTtmlClock(m.groupValues[2]) ?: continue
            val txt = cleanLine(m.groupValues[3].replace("\\N", "\n").replace("\\n", "\n"))
            if (txt.isNotEmpty() && e > s) out.add(Cue(s, e, txt))
        }
        out.sortBy { it.startMs }
        return out
    }

    private fun toMs(h: String, m: String, s: String, ms: String): Long {
        val hh = h.toLongOrNull() ?: 0L
        val mm = m.toLongOrNull() ?: 0L
        val ss = s.toLongOrNull() ?: 0L
        val millis = when (ms.length) {
            1 -> (ms.toLongOrNull() ?: 0L) * 100L
            2 -> (ms.toLongOrNull() ?: 0L) * 10L
            else -> ms.take(3).toLongOrNull() ?: 0L
        }
        return ((hh * 3600L) + (mm * 60L) + ss) * 1000L + millis
    }

    private fun cleanLine(line: String): String {
        var s = line
            .replace(ASS_TAG_RX, "")
            .replace(HTML_TAG_RX, "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
        if (s.contains("&#")) {
            s = NUM_ENTITY_DEC_RX.replace(s) { m -> m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: "" }
            s = NUM_ENTITY_HEX_RX.replace(s) { m -> m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: "" }
        }
        return s.replace(MULTI_SPACE_RX, " ").trim()
    }

    /** O(log N) binary-search lookup of active subtitle lines at [positionMs] with [offsetMs] sync shift + rolling dedup. */
    fun activeLinesAt(cues: List<Cue>, positionMs: Long, offsetMs: Long): List<String> {
        if (cues.isEmpty()) return emptyList()
        val t = positionMs - offsetMs
        if (t < 0L) return emptyList()
        var lo = 0
        var hi = cues.lastIndex
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= t) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (idx < 0) return emptyList()
        val rawLines = ArrayList<String>(4)
        val minIdx = (idx - 8).coerceAtLeast(0)
        for (j in minIdx..idx) {
            val c = cues[j]
            if (t in c.startMs..c.endMs) {
                for (ln in c.text.split('\n')) {
                    val trimmed = ln.trim()
                    if (trimmed.isNotEmpty() && trimmed !in rawLines) rawLines.add(trimmed)
                }
            }
        }
        return if (rawLines.size <= 2) rawLines else rawLines.takeLast(2)
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("liquid", Context.MODE_PRIVATE)

    fun textSizeIdx(ctx: Context): Int = prefs(ctx).getInt("subSize", 1).coerceIn(0, 3)
    fun setTextSizeIdx(ctx: Context, idx: Int) { prefs(ctx).edit().putInt("subSize", idx.coerceIn(0, 3)).apply() }

    fun colorIdx(ctx: Context): Int = prefs(ctx).getInt("subColor", 0).coerceIn(0, 2)
    fun setColorIdx(ctx: Context, idx: Int) { prefs(ctx).edit().putInt("subColor", idx.coerceIn(0, 2)).apply() }

    fun bgIdx(ctx: Context): Int = prefs(ctx).getInt("subBg", 0).coerceIn(0, 2)
    fun setBgIdx(ctx: Context, idx: Int) { prefs(ctx).edit().putInt("subBg", idx.coerceIn(0, 2)).apply() }

    fun fontSizeSp(idx: Int): Float = when (idx) {
        0 -> 13f
        2 -> 19f
        3 -> 23f
        else -> 16f
    }

    fun textColor(idx: Int): Color = when (idx) {
        1 -> Color(0xFFFFD60A)
        2 -> Color(0xFF64D2FF)
        else -> Color.White
    }

    fun bgAlpha(idx: Int): Float = when (idx) {
        1 -> 0.42f
        2 -> 0.0f
        else -> 0.72f
    }

    fun formatOffset(ms: Long): String {
        if (ms == 0L) return "0.0s"
        val sign = if (ms > 0L) "+" else "-"
        val absMs = kotlin.math.abs(ms)
        val sec = absMs / 1000L
        val tenths = (absMs % 1000L) / 100L
        return "$sign$sec.${tenths}s"
    }
}
