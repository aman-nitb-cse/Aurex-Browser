package com.aurex.browser

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.Color

/**
 * External SRT & WebVTT subtitle engine + persisted style customization for PlayerActivity.
 */
internal object Subtitles {
    data class Cue(
        val startMs: Long,
        val endMs: Long,
        val text: String
    )

    private val TIME_LINE_RX = Regex(
        """^\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{1,3})\s*-->\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{1,3})"""
    )
    private val HTML_TAG_RX = Regex("""<[^>]+>""")
    private val ASS_TAG_RX = Regex("""\{\\[^}]+\}""")

    fun parseUri(ctx: Context, uri: Uri): Pair<String, List<Cue>>? {
        val name = queryName(ctx, uri).ifBlank { uri.lastPathSegment?.substringAfterLast('/') ?: "Subtitles" }
        val text = runCatching {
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
                val bytes = out.toByteArray()
                val charset = when {
                    bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE
                    bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE
                    else -> Charsets.UTF_8
                }
                String(bytes, charset)
            }
        }.getOrNull() ?: return null
        return name to parse(text)
    }

    private fun queryName(ctx: Context, uri: Uri): String = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0).orEmpty() else ""
        }.orEmpty()
    }.getOrDefault("")

    fun parse(raw: String): List<Cue> {
        val clean = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val lines = clean.split('\n')
        val out = ArrayList<Cue>(lines.size / 4)
        var i = 0
        while (i < lines.size) {
            val l = lines[i].trim()
            if (l.isEmpty() || l.startsWith("WEBVTT", true) || l.startsWith("NOTE", true) || l.startsWith("STYLE", true) || l.startsWith("REGION", true)) {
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

    private fun cleanLine(line: String): String = line
        .replace(ASS_TAG_RX, "")
        .replace(HTML_TAG_RX, "")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")
        .trim()

    /** O(log N) binary-search lookup of active subtitle lines at [positionMs] with [offsetMs] sync shift. */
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
        val res = ArrayList<String>(2)
        val minIdx = (idx - 8).coerceAtLeast(0)
        for (j in minIdx..idx) {
            val c = cues[j]
            if (t in c.startMs..c.endMs) res.add(c.text)
        }
        return res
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
