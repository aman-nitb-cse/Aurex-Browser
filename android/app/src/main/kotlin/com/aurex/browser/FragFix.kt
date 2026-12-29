package com.aurex.browser

import java.io.File
import java.io.RandomAccessFile

object FragFix {

    private val fixCache = object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 64
    }

    fun localFile(url: String): File? {
        val p = when {
            url.startsWith("file:", true) -> android.net.Uri.parse(url).path
            url.startsWith("/") -> url
            else -> null
        }
        return p?.let { File(it) }?.takeIf { it.isFile }
    }

    private fun u32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
            ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)

    private fun u64(b: ByteArray, o: Int): Long = (u32(b, o) shl 32) or u32(b, o + 4)

    private val MP4_EXTS = setOf("mp4", "m4v", "mov", "f4v", "3gp", "3g2")

    fun needsFix(f: File): Boolean {
        val ext = f.extension.lowercase(java.util.Locale.US)
        if (ext.isNotEmpty() && ext !in MP4_EXTS) return false
        val key = "${f.absolutePath}|${f.length()}|${f.lastModified()}"
        synchronized(fixCache) {
            fixCache[key]?.let { return it }
        }
        val result = runCatching {
            RandomAccessFile(f, "r").use { raf ->
                val len = raf.length()
                val h = ByteArray(16)
                var pos = 0L
                var n = 0
                var moofs = 0
                var sidxBefore = false
                var sidxAfter = false
                while (pos + 8 <= len && n < 400 && moofs < 2) {
                    raf.seek(pos)
                    raf.readFully(h, 0, 8)
                    var size = u32(h, 0)
                    val type = String(h, 4, 4, Charsets.ISO_8859_1)
                    if (size == 1L) {
                        if (pos + 16 > len) break
                        raf.readFully(h, 8, 8)
                        size = u64(h, 8)
                    } else if (size == 0L) size = len - pos
                    if (size < 8L) break
                    if (type == "moof") moofs++
                    else if (type == "sidx") { if (moofs == 0) sidxBefore = true else sidxAfter = true }
                    pos += size
                    n++
                }
                moofs > 0 && (!sidxBefore || sidxAfter)
            }
        }.getOrDefault(false)
        synchronized(fixCache) {
            fixCache[key] = result
        }
        return result
    }
}
