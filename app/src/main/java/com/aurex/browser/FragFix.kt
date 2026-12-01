package com.aurex.browser

import java.io.File
import java.io.RandomAccessFile

/**
 * Detects downloaded fragmented MP4 (HLS fMP4) files that lack a full seek index (sidx) so
 * [PlayerActivity] routes them through [FragIndex.IndexedExtractor] with instant seeking.
 */
object FragFix {
    /** The file behind a local player url (file:// or plain path), or null. */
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

    /**
     * True for a fragmented MP4 (moof boxes) that has no usable index: no sidx before the first fragment,
     * or one sidx per fragment. Reads box headers only (~hundreds of bytes), instant even on multi-GB files.
     */
    fun needsFix(f: File): Boolean = runCatching {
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
}
