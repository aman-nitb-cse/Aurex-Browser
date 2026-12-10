package com.aurex.browser

import android.graphics.Bitmap
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.Locale
import kotlin.math.min

/**
 * Pure-Kotlin, zero-dependency Microsoft OLE2 Compound File Binary Format (CFBF) reader
 * supporting legacy Office 97–2003 documents:
 *  - `.doc` (Word Binary FIB + Piece Table / Clx + Word 6/95 fallback)
 *  - `.ppt` / `.pps` (PowerPoint Binary Record Tree: SlideListWithText + Slide PPDrawing + Notes)
 *  - `.xls` (Excel BIFF8 Workbook: BOUNDSHEET + SST/CONTINUE + NUMBER/RK/MULRK/LABEL/FORMULA)
 */
internal object Ole2OfficeParser {
    private val LIST_NUM_RE = Regex("""^(\d{1,3}[.)]|[a-zA-Z][.)])\s+(.+)$""")
    private val OLE2_MAGIC = byteArrayOf(
        0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
        0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
    )
    private const val MAX_FILE_BYTES = 48 * 1024 * 1024
    private const val MAX_STREAM_BYTES = 32 * 1024 * 1024
    private val CP1252: Charset = runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)

    fun isOle2File(file: File): Boolean {
        val head = ByteArray(8)
        val n = runCatching { FileInputStream(file).use { it.read(head) } }.getOrDefault(0)
        if (n < 8) return false
        for (i in 0 until 8) if (head[i] != OLE2_MAGIC[i]) return false
        return true
    }

    private fun u16(b: ByteArray, off: Int): Int {
        if (off < 0 || off + 2 > b.size) return 0
        return (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)
    }

    private fun i32(b: ByteArray, off: Int): Int {
        if (off < 0 || off + 4 > b.size) return 0
        return (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
    }

    private fun u32(b: ByteArray, off: Int): Long = i32(b, off).toLong() and 0xFFFFFFFFL

    private fun i64(b: ByteArray, off: Int): Long {
        if (off < 0 || off + 8 > b.size) return 0L
        return u32(b, off) or (u32(b, off + 4) shl 32)
    }

    // ── Core OLE2 Compound File Reader ───────────────────────────────────────

    private class DirEntry(
        val id: Int,
        val name: String,
        val objType: Int,
        val leftSib: Int,
        val rightSib: Int,
        val childId: Int,
        val startSector: Int,
        val size: Long
    )

    private class Ole2Doc(private val raw: ByteArray) {
        private val sectorShift: Int = u16(raw, 0x1E).coerceIn(9, 12)
        private val sectorSize: Int = 1 shl sectorShift
        private val miniSectorShift: Int = u16(raw, 0x20).coerceIn(5, 8)
        private val miniSectorSize: Int = 1 shl miniSectorShift
        private val firstDirSector: Int = i32(raw, 0x30)
        private val miniStreamCutoff: Long = u32(raw, 0x38).takeIf { it in 512L..65536L } ?: 4096L
        private val firstMiniFatSector: Int = i32(raw, 0x3C)
        private val firstDifatSector: Int = i32(raw, 0x44)
        private val numDifatSectors: Int = i32(raw, 0x48).coerceIn(0, 4096)

        private val fat: IntArray
        private val entries: List<DirEntry>
        private val miniFat: IntArray
        private val miniStream: ByteArray

        init {
            val fatSectors = ArrayList<Int>(128)
            for (i in 0 until 109) {
                val sid = i32(raw, 0x4C + i * 4)
                if (sid >= 0) fatSectors.add(sid)
            }
            var difatSid = firstDifatSector
            val seenDifat = HashSet<Int>()
            val perDifat = (sectorSize / 4) - 1
            var dStep = 0
            while (difatSid >= 0 && dStep < numDifatSectors && seenDifat.add(difatSid)) {
                val base = sectorOffset(difatSid)
                if (base < 0 || base + sectorSize > raw.size) break
                for (i in 0 until perDifat) {
                    val sid = i32(raw, base + i * 4)
                    if (sid >= 0) fatSectors.add(sid)
                }
                difatSid = i32(raw, base + perDifat * 4)
                dStep++
            }

            val intsPerSec = sectorSize / 4
            val fatList = IntArray(fatSectors.size * intsPerSec)
            fatSectors.forEachIndexed { idx, sid ->
                val base = sectorOffset(sid)
                if (base >= 0 && base + sectorSize <= raw.size) {
                    val dstOff = idx * intsPerSec
                    for (j in 0 until intsPerSec) {
                        fatList[dstOff + j] = i32(raw, base + j * 4)
                    }
                }
            }
            fat = fatList

            val dirBytes = readFatChain(firstDirSector, -1L)
            val parsedEntries = ArrayList<DirEntry>()
            var pos = 0
            var did = 0
            while (pos + 128 <= dirBytes.size) {
                val objType = dirBytes[pos + 66].toInt() and 0xFF
                val nameByteLen = (u16(dirBytes, pos + 64) - 2).coerceIn(0, 62)
                val name = if (nameByteLen > 0 && (objType == 1 || objType == 2 || objType == 5)) {
                    String(dirBytes, pos, nameByteLen, Charsets.UTF_16LE).trim('\u0000')
                } else ""
                val leftSib = i32(dirBytes, pos + 68)
                val rightSib = i32(dirBytes, pos + 72)
                val childId = i32(dirBytes, pos + 76)
                val startSec = i32(dirBytes, pos + 116)
                val sz = if (sectorShift == 9) u32(dirBytes, pos + 120) else i64(dirBytes, pos + 120).coerceAtLeast(0L)
                parsedEntries.add(DirEntry(did, name, objType, leftSib, rightSib, childId, startSec, sz))
                pos += 128
                did++
            }
            entries = parsedEntries

            val miniFatBytes = if (firstMiniFatSector >= 0) readFatChain(firstMiniFatSector, -1L) else ByteArray(0)
            miniFat = IntArray(miniFatBytes.size / 4) { idx -> i32(miniFatBytes, idx * 4) }
            val root = entries.firstOrNull { it.objType == 5 }
            miniStream = if (root != null && root.startSector >= 0 && root.size > 0L) {
                readFatChain(root.startSector, root.size)
            } else ByteArray(0)
        }

        private fun sectorOffset(sid: Int): Int {
            val off = (sid.toLong() + 1L) * sectorSize.toLong()
            return if (off in 0L..Int.MAX_VALUE.toLong()) off.toInt() else -1
        }

        private fun readFatChain(startSid: Int, expectedSize: Long): ByteArray {
            if (startSid < 0 || startSid >= fat.size) return ByteArray(0)
            val cap = if (expectedSize > 0L) min(expectedSize, MAX_STREAM_BYTES.toLong()).toInt() else MAX_STREAM_BYTES
            val out = java.io.ByteArrayOutputStream(min(cap, 262_144))
            var sid = startSid
            val seen = HashSet<Int>()
            while (sid >= 0 && sid < fat.size && seen.add(sid) && out.size() < cap) {
                val base = sectorOffset(sid)
                if (base < 0 || base >= raw.size) break
                val avail = min(sectorSize, raw.size - base)
                val take = min(avail, cap - out.size())
                if (take > 0) out.write(raw, base, take)
                sid = fat[sid]
            }
            return out.toByteArray()
        }

        private fun readMiniChain(startSid: Int, expectedSize: Long): ByteArray {
            if (startSid < 0 || startSid >= miniFat.size || miniStream.isEmpty()) return ByteArray(0)
            val cap = min(expectedSize, MAX_STREAM_BYTES.toLong()).toInt().coerceAtLeast(0)
            val out = java.io.ByteArrayOutputStream(min(cap, 65_536))
            var sid = startSid
            val seen = HashSet<Int>()
            while (sid >= 0 && sid < miniFat.size && seen.add(sid) && out.size() < cap) {
                val base = sid * miniSectorSize
                if (base < 0 || base >= miniStream.size) break
                val avail = min(miniSectorSize, miniStream.size - base)
                val take = min(avail, cap - out.size())
                if (take > 0) out.write(miniStream, base, take)
                sid = miniFat[sid]
            }
            return out.toByteArray()
        }

        fun hasStream(name: String): Boolean =
            entries.any { it.objType == 2 && it.name.equals(name, ignoreCase = true) }

        private fun readEntryBytes(e: DirEntry): ByteArray {
            if (e.size <= 0L || e.startSector < 0) return ByteArray(0)
            return if (e.size < miniStreamCutoff) readMiniChain(e.startSector, e.size) else readFatChain(e.startSector, e.size)
        }

        private fun collectDirectChildren(parentId: Int): List<DirEntry> {
            val parent = entries.getOrNull(parentId) ?: return emptyList()
            val rootChild = parent.childId
            if (rootChild < 0 || rootChild >= entries.size) return emptyList()
            val out = ArrayList<DirEntry>()
            val stack = ArrayDeque<Int>()
            val visited = HashSet<Int>()
            stack.add(rootChild)
            while (stack.isNotEmpty() && visited.size < 4096) {
                val id = stack.removeLast()
                if (id < 0 || id >= entries.size || !visited.add(id)) continue
                val e = entries[id]
                if (e.objType == 1 || e.objType == 2) out.add(e)
                if (e.leftSib >= 0) stack.add(e.leftSib)
                if (e.rightSib >= 0) stack.add(e.rightSib)
            }
            return out
        }

        private fun collectSubtreeStreams(storageId: Int, prefix: String, dest: MutableMap<String, ByteArray>, depth: Int = 0) {
            if (depth > 4 || dest.size >= 48) return
            for (ch in collectDirectChildren(storageId)) {
                val key = if (prefix.isEmpty()) ch.name else "$prefix/${ch.name}"
                if (ch.objType == 2 && ch.size in 1L..(12L * 1024L * 1024L)) {
                    dest[key] = readEntryBytes(ch)
                } else if (ch.objType == 1) {
                    collectSubtreeStreams(ch.id, key, dest, depth + 1)
                }
            }
        }

        fun readStream(name: String): ByteArray? {
            val e = entries.firstOrNull { it.objType == 2 && it.name.equals(name, ignoreCase = true) } ?: return null
            return readEntryBytes(e)
        }

        /** Extracts every `ObjectPool/_<id>` embedded OLE storage (charts, equations, drawings) with all its streams. */
        fun readObjectPool(): Map<String, Map<String, ByteArray>> {
            val poolStorage = entries.firstOrNull { it.objType == 1 && it.name.equals("ObjectPool", ignoreCase = true) }
                ?: return emptyMap()
            val out = LinkedHashMap<String, Map<String, ByteArray>>()
            for (sub in collectDirectChildren(poolStorage.id)) {
                if (sub.objType == 1 && sub.name.isNotEmpty()) {
                    val streams = LinkedHashMap<String, ByteArray>()
                    collectSubtreeStreams(sub.id, "", streams)
                    if (streams.isNotEmpty()) out[sub.name] = streams
                }
            }
            return out
        }
    }

    private fun openOle2(file: File): Ole2Doc? = runCatching {
        if (!file.isFile || file.length() < 512L || file.length() > MAX_FILE_BYTES) return@runCatching null
        val bytes = file.readBytes()
        if (bytes.size < 512) return@runCatching null
        for (i in 0 until 8) if (bytes[i] != OLE2_MAGIC[i]) return@runCatching null
        Ole2Doc(bytes)
    }.getOrNull()

    fun sniffOle2Kind(file: File): FileKind? {
        val doc = openOle2(file) ?: return null
        return when {
            doc.hasStream("PowerPoint Document") -> FileKind.PPTX
            doc.hasStream("WordDocument") -> FileKind.DOCX
            doc.hasStream("Workbook") || doc.hasStream("Book") -> FileKind.XLSX
            else -> null
        }
    }

    // ── Shared OLE2 Escher BLIP & Embedded Image Extractor ───────────────────

    private fun extractEscherBlips(stream: ByteArray, maxImages: Int = if (PerfTier.low) 18 else 42, darkMode: Boolean = false): List<Bitmap> {
        val out = ArrayList<Bitmap>()
        var pos = 0
        val n = stream.size
        while (pos + 8 <= n && out.size < maxImages) {
            val verInst = u16(stream, pos)
            val inst = verInst ushr 4
            val recType = u16(stream, pos + 2)
            val recLen = u32(stream, pos + 4).toInt()
            if (recLen <= 0 || pos + 8L + recLen.toLong() > n.toLong()) break
            val body = pos + 8
            val recEnd = body + recLen

            val bmp: Bitmap? = when (recType) {
                0xF01A, 0xF01B -> { // EMF / WMF Vector Metafile (Charts & Diagrams!)
                    MetafileRenderer.decodeEscherMetafileBlip(stream, body, recEnd, recType, inst, darkMode = darkMode)
                }
                0xF01D, 0xF02A -> { // JPEG
                    val uidBytes = if (inst == 0x46B || inst == 0x6E3) 32 else 16
                    val dataOff = body + uidBytes + 1
                    if (dataOff < recEnd) FileViewerEngine.decodeImageBytesBounded(stream.copyOfRange(dataOff, recEnd)) else null
                }
                0xF01E -> { // PNG
                    val uidBytes = if (inst == 0x6E1) 32 else 16
                    val dataOff = body + uidBytes + 1
                    if (dataOff < recEnd) FileViewerEngine.decodeImageBytesBounded(stream.copyOfRange(dataOff, recEnd)) else null
                }
                0xF01F -> { // DIB (headerless BMP)
                    val uidBytes = if (inst == 0x7A9) 32 else 16
                    val dataOff = body + uidBytes + 1
                    if (dataOff < recEnd) FileViewerEngine.decodeDibBytesBounded(stream.copyOfRange(dataOff, recEnd)) else null
                }
                0xF007 -> { // OfficeArtFBSE wrapper containing nested BLIP
                    val nameLen = if (body + 33 < recEnd) (stream[body + 33].toInt() and 0xFF) else 0
                    val nested = body + 36 + nameLen * 2
                    if (nested + 8 < recEnd) {
                        val sub = extractEscherBlips(stream.copyOfRange(nested, recEnd), 1, darkMode)
                        sub.firstOrNull()
                    } else null
                }
                else -> null
            }
            if (bmp != null) out.add(bmp)
            pos = recEnd
        }
        return out
    }

    /** Fallback raw PNG/JPEG carver for Word `Data` / `WordDocument` streams (handles PICF & Escher wrappers). */
    private fun carveRawImages(stream: ByteArray, maxImages: Int = if (PerfTier.low) 14 else 28): List<Bitmap> {
        val out = ArrayList<Bitmap>()
        val seenHashes = HashSet<Int>()
        val n = stream.size
        var i = 0
        while (i + 16 < n && out.size < maxImages) {
            // PNG signature: 89 50 4E 47 0D 0A 1A 0A
            if (stream[i] == 0x89.toByte() && stream[i + 1] == 0x50.toByte() &&
                stream[i + 2] == 0x4E.toByte() && stream[i + 3] == 0x47.toByte() &&
                stream[i + 4] == 0x0D.toByte() && stream[i + 5] == 0x0A.toByte() &&
                stream[i + 6] == 0x1A.toByte() && stream[i + 7] == 0x0A.toByte()
            ) {
                // Walk PNG chunks cleanly to exact IEND end
                var p = i + 8
                var endPos = -1
                while (p + 12 <= n) {
                    val cLen = ((stream[p].toInt() and 0xFF) shl 24) or ((stream[p + 1].toInt() and 0xFF) shl 16) or
                        ((stream[p + 2].toInt() and 0xFF) shl 8) or (stream[p + 3].toInt() and 0xFF)
                    if (cLen < 0 || p + 12L + cLen.toLong() > n.toLong()) break
                    val isIend = stream[p + 4] == 'I'.code.toByte() && stream[p + 5] == 'E'.code.toByte() &&
                        stream[p + 6] == 'N'.code.toByte() && stream[p + 7] == 'D'.code.toByte()
                    p += 12 + cLen
                    if (isIend) { endPos = p; break }
                }
                if (endPos > i + 64 && endPos - i <= 12 * 1024 * 1024) {
                    val slice = stream.copyOfRange(i, endPos)
                    val sig = slice.size * 31 + (slice[32].toInt() and 0xFF) * 17 + (slice[slice.size / 2].toInt() and 0xFF)
                    if (seenHashes.add(sig)) {
                        FileViewerEngine.decodeImageBytesBounded(slice)?.let { out.add(it) }
                    }
                    i = endPos
                    continue
                }
            }
            // JPEG signature: FF D8 FF (E0/E1/E2/DB/EE/FE)
            if (stream[i] == 0xFF.toByte() && stream[i + 1] == 0xD8.toByte() && stream[i + 2] == 0xFF.toByte()) {
                val m = stream[i + 3].toInt() and 0xFF
                if (m in setOf(0xE0, 0xE1, 0xE2, 0xDB, 0xEE, 0xFE, 0xC0)) {
                    var p = i + 2
                    var endPos = -1
                    var steps = 0
                    while (p + 4 <= n && steps++ < 4096) {
                        if (stream[p] != 0xFF.toByte()) { p++; continue }
                        while (p < n && stream[p] == 0xFF.toByte()) p++
                        if (p >= n) break
                        val marker = stream[p++].toInt() and 0xFF
                        if (marker == 0xD9) { endPos = p; break } // EOI
                        if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) continue
                        if (marker == 0xDA) { // Start of Scan: scan until FF D9
                            while (p + 1 < n) {
                                if (stream[p] == 0xFF.toByte() && stream[p + 1] == 0xD9.toByte()) {
                                    endPos = p + 2
                                    break
                                }
                                p++
                            }
                            break
                        }
                        if (p + 2 > n) break
                        val segLen = ((stream[p].toInt() and 0xFF) shl 8) or (stream[p + 1].toInt() and 0xFF)
                        if (segLen < 2 || p + segLen > n) break
                        p += segLen
                    }
                    if (endPos > i + 256 && endPos - i <= 12 * 1024 * 1024) {
                        val slice = stream.copyOfRange(i, endPos)
                        val sig = slice.size * 31 + (slice[24].toInt() and 0xFF) * 17 + (slice[slice.size / 2].toInt() and 0xFF)
                        if (seenHashes.add(sig)) {
                            FileViewerEngine.decodeImageBytesBounded(slice)?.let { out.add(it) }
                        }
                        i = endPos
                        continue
                    }
                }
            }
            i++
        }
        return out
    }

    // ── 1. Legacy PowerPoint (.ppt / .pps) Parser (Text + Title + Pictures + Notes) ──

    private val PPT_PLACEHOLDER_RE = Regex(
        "^(Click to edit Master|Click to add (title|subtitle|text|notes)|Second level|Third level|Fourth level|Fifth level|Object Area for AutoLayouts|\\*|<#>|‹#›)$",
        RegexOption.IGNORE_CASE
    )

    private fun cleanPptText(raw: String): List<String> {
        val normalized = raw
            .replace('\r', '\n')
            .replace('\u000B', '\n')
            .replace("\u0000", "")
        return normalized.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !PPT_PLACEHOLDER_RE.matches(it) }
    }

    private class LegacySlideBucket {
        var title: String = ""
        var subtitle: String = ""
        val bullets = ArrayList<SlideBullet>()
        val pibIds = LinkedHashSet<Int>()
        val notes = ArrayList<String>()
    }

    fun parseLegacyPpt(file: File): List<SlideData> = runCatching {
        val ole = openOle2(file) ?: return@runCatching emptyList()
        val stream = ole.readStream("PowerPoint Document") ?: return@runCatching emptyList()
        if (stream.size < 8) return@runCatching emptyList()

        val currentUserStream = ole.readStream("Current User")
        val pictureStream = ole.readStream("Pictures")

        // 100% Coordinate-Accurate Legacy .PPT Engine (Master shapes, ColorScheme, Tables, EMF/WMF Charts, Exact Typography)
        val accurate = runCatching {
            PptLegacyAccurateEngine.parse(stream, currentUserStream, pictureStream)
        }.getOrDefault(emptyList())
        if (accurate.isNotEmpty() && accurate.any { it.elements.isNotEmpty() }) {
            return@runCatching accurate
        }

        // Fallback text + image extractor for heavily stripped/non-standard .ppt files
        val pictures: List<Bitmap> = if (pictureStream != null && pictureStream.size >= 16) {
            extractEscherBlips(pictureStream).ifEmpty { carveRawImages(pictureStream) }
        } else emptyList()

        var pptWidthPt = 720f   // Legacy .ppt default 4:3 (10 in x 7.5 in)
        var pptHeightPt = 540f
        var masterBgArgb: Int? = null
        val slideBgMap = HashMap<Int, Int>()
        val listSlides = ArrayList<LegacySlideBucket>()
        val listNotes = ArrayList<MutableList<String>>()
        val slideContainers = ArrayList<LegacySlideBucket>()
        val notesContainers = ArrayList<MutableList<String>>()
        val looseLines = ArrayList<String>()

        fun readAtomLines(recType: Int, start: Int, len: Int): List<String> {
            if (len <= 0 || start + len > stream.size) return emptyList()
            val text = when (recType) {
                0x0FA0 -> String(stream, start, len and 0x7FFFFFFE, Charsets.UTF_16LE)
                0x0FA8 -> String(stream, start, len, CP1252)
                else -> return emptyList()
            }
            return cleanPptText(text)
        }

        fun addTypedText(bucket: LegacySlideBucket, textHeaderType: Int, lines: List<String>) {
            if (lines.isEmpty()) return
            when (textHeaderType) {
                0, 6 -> { // Title / CenterTitle
                    if (bucket.title.isEmpty()) bucket.title = lines.joinToString(" ")
                    else lines.forEach { bucket.bullets.add(SlideBullet(it, level = 0)) }
                }
                5 -> { // CenterBody (subtitle on title slide)
                    if (bucket.subtitle.isEmpty()) bucket.subtitle = lines.joinToString("\n")
                    else lines.forEach { bucket.bullets.add(SlideBullet(it, level = 0)) }
                }
                2 -> bucket.notes.addAll(lines)
                else -> lines.forEach { bucket.bullets.add(SlideBullet(it, level = 0)) }
            }
        }

        fun parseFoptPibs(start: Int, end: Int, propCount: Int, dest: MutableSet<Int>) {
            var p = start
            var read = 0
            while (p + 6 <= end && read < propCount) {
                val pid = u16(stream, p) and 0x3FFF
                val value = i32(stream, p + 2)
                if (pid == 0x0104 && value > 0) dest.add(value) // pib (1-based index into Pictures stream)
                p += 6
                read++
            }
        }

        fun walkSlideList(start: Int, end: Int, target: MutableList<LegacySlideBucket>) {
            var pos = start
            var curBucket: LegacySlideBucket? = null
            var curTextType = -1
            while (pos + 8 <= end) {
                val recType = u16(stream, pos + 2)
                val recLen = u32(stream, pos + 4).toInt().coerceIn(0, end - (pos + 8))
                val body = pos + 8
                when (recType) {
                    0x03F3 -> {
                        curBucket = LegacySlideBucket()
                        curTextType = -1
                        target.add(curBucket)
                    }
                    0x0F9F -> if (recLen >= 4) {
                        curTextType = i32(stream, body)
                    }
                    0x0FA0, 0x0FA8 -> {
                        val lines = readAtomLines(recType, body, recLen)
                        if (lines.isNotEmpty()) {
                            val b = curBucket ?: LegacySlideBucket().also { target.add(it); curBucket = it }
                            addTypedText(b, curTextType, lines)
                        }
                    }
                }
                pos = body + recLen
            }
        }

        fun walkNotesList(start: Int, end: Int, target: MutableList<MutableList<String>>) {
            var pos = start
            var cur: MutableList<String>? = null
            while (pos + 8 <= end) {
                val recType = u16(stream, pos + 2)
                val recLen = u32(stream, pos + 4).toInt().coerceIn(0, end - (pos + 8))
                val body = pos + 8
                when (recType) {
                    0x03F3 -> { cur = ArrayList(); target.add(cur) }
                    0x0FA0, 0x0FA8 -> {
                        val lines = readAtomLines(recType, body, recLen)
                        if (lines.isNotEmpty()) {
                            val b = cur ?: ArrayList<String>().also { target.add(it); cur = it }
                            b.addAll(lines)
                        }
                    }
                }
                pos = body + recLen
            }
        }

        fun walkSlideContainer(start: Int, end: Int, bucket: LegacySlideBucket, depth: Int) {
            if (depth > 18) return
            var pos = start
            var curTextType = -1
            while (pos + 8 <= end) {
                val verInst = u16(stream, pos)
                val ver = verInst and 0x0F
                val inst = verInst ushr 4
                val recType = u16(stream, pos + 2)
                val recLen = u32(stream, pos + 4).toInt().coerceIn(0, end - (pos + 8))
                val body = pos + 8
                val recEnd = body + recLen
                when (recType) {
                    0x0F9F -> if (recLen >= 4) curTextType = i32(stream, body)
                    0x0FA0, 0x0FA8 -> addTypedText(bucket, curTextType, readAtomLines(recType, body, recLen))
                    0xF00B, 0xF122 -> parseFoptPibs(body, recEnd, inst, bucket.pibIds)
                    else -> {
                        val isContainer = ver == 0x0F || recType == 0xF00D || recType == 0x040C || recType == 0x03F1
                        if (isContainer && recLen >= 8) walkSlideContainer(body, recEnd, bucket, depth + 1)
                    }
                }
                pos = recEnd
            }
        }

        fun walkRoot(start: Int, end: Int, depth: Int) {
            if (depth > 16) return
            var pos = start
            while (pos + 8 <= end) {
                val verInst = u16(stream, pos)
                val ver = verInst and 0x0F
                val inst = verInst ushr 4
                val recType = u16(stream, pos + 2)
                val recLen = u32(stream, pos + 4).toInt().coerceIn(0, end - (pos + 8))
                val body = pos + 8
                val recEnd = body + recLen

                // Skip Master & Handout templates
                if (recType == 0x03F8 || recType == 0x03F2 || recType == 0x0FC9) {
                    pos = recEnd
                    continue
                }
                when (recType) {
                    0x03E8 -> { // RT_Document (later revision wins)
                        listSlides.clear()
                        listNotes.clear()
                        walkRoot(body, recEnd, depth + 1)
                    }
                    0x03E9 -> { // RT_DocumentAtom: slideSizeX, slideSizeY in master units (1/8 pt)
                        if (recLen >= 8) {
                            val sx = i32(stream, body) / 8f
                            val sy = i32(stream, body + 4) / 8f
                            if (sx in 200f..3000f && sy in 150f..2500f) {
                                pptWidthPt = sx
                                pptHeightPt = sy
                            }
                        }
                    }
                    0x07F0 -> { // RT_ColorSchemeAtom (first COLORREF = background BGR0)
                        if (recLen >= 4 && masterBgArgb == null) {
                            val r = stream[body].toInt() and 0xFF
                            val g = stream[body + 1].toInt() and 0xFF
                            val b = stream[body + 2].toInt() and 0xFF
                            masterBgArgb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        }
                    }
                    0x0FF0 -> when (inst) {
                        0 -> walkSlideList(body, recEnd, listSlides)
                        2 -> walkNotesList(body, recEnd, listNotes)
                    }
                    0x03EE -> { // RT_Slide
                        val b = LegacySlideBucket()
                        walkSlideContainer(body, recEnd, b, depth + 1)
                        // Check for slide-level ColorSchemeAtom (0x07F0) inside this RT_Slide
                        var sp = body
                        while (sp + 8 <= recEnd) {
                            val rt = u16(stream, sp + 2)
                            val rl = u32(stream, sp + 4).toInt().coerceIn(0, recEnd - (sp + 8))
                            if (rt == 0x07F0 && rl >= 4) {
                                val r = stream[sp + 8].toInt() and 0xFF
                                val g = stream[sp + 9].toInt() and 0xFF
                                val bl = stream[sp + 10].toInt() and 0xFF
                                slideBgMap[slideContainers.size] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
                                break
                            }
                            sp += 8 + rl
                        }
                        slideContainers.add(b)
                    }
                    0x03F0 -> { // RT_Notes
                        val nb = LegacySlideBucket()
                        walkSlideContainer(body, recEnd, nb, depth + 1)
                        val nl = buildList {
                            if (nb.title.isNotEmpty()) add(nb.title)
                            nb.bullets.forEach { add(it.text) }
                            addAll(nb.notes)
                        }
                        if (nl.isNotEmpty()) notesContainers.add(nl.toMutableList())
                    }
                    0x0FA0, 0x0FA8 -> looseLines.addAll(readAtomLines(recType, body, recLen))
                    else -> if (ver == 0x0F && recLen >= 8) walkRoot(body, recEnd, depth + 1)
                }
                pos = recEnd
            }
        }

        walkRoot(0, stream.size, 0)

        val mergedCount = maxOf(listSlides.size, slideContainers.size)
        val out = ArrayList<SlideData>()
        val usedPicIndices = HashSet<Int>()

        if (mergedCount > 0) {
            for (i in 0 until mergedCount) {
                val ls = listSlides.getOrNull(i)
                val sc = slideContainers.getOrNull(i)
                val title = ls?.title?.ifBlank { sc?.title.orEmpty() } ?: sc?.title.orEmpty()
                val subtitle = ls?.subtitle?.ifBlank { sc?.subtitle.orEmpty() } ?: sc?.subtitle.orEmpty()
                val seenText = LinkedHashSet<String>()
                if (title.isNotEmpty()) seenText.add(title)
                if (subtitle.isNotEmpty()) seenText.add(subtitle)
                val bullets = ArrayList<SlideBullet>()
                ls?.bullets?.forEach { if (seenText.add(it.text)) bullets.add(it) }
                sc?.bullets?.forEach { if (seenText.add(it.text)) bullets.add(it) }

                val slideImgs = ArrayList<Bitmap>()
                sc?.pibIds?.forEach { pib ->
                    val picIdx = pib - 1
                    if (picIdx in pictures.indices && slideImgs.size < 4) {
                        slideImgs.add(pictures[picIdx])
                        usedPicIndices.add(picIdx)
                    }
                }
                val notes = (listNotes.getOrNull(i).orEmpty() + notesContainers.getOrNull(i).orEmpty() +
                    ls?.notes.orEmpty() + sc?.notes.orEmpty())
                    .distinct()
                    .filterNot { it == (i + 1).toString() || it == "*" }
                    .joinToString("\n")

                if (title.isNotEmpty() || subtitle.isNotEmpty() || bullets.isNotEmpty() || slideImgs.isNotEmpty() || notes.isNotEmpty()) {
                    var finalTitle = title
                    if (finalTitle.isEmpty() && bullets.isNotEmpty() && slideImgs.isEmpty()) {
                        finalTitle = bullets.removeAt(0).text
                    }
                    val slideNo = out.size + 1
                    val plainLines = buildList {
                        if (subtitle.isNotBlank()) add(subtitle)
                        bullets.forEach { add(it.text) }
                    }
                    out.add(
                        SlideData(
                            number = slideNo,
                            title = finalTitle.ifBlank { if (slideImgs.isNotEmpty() && bullets.isEmpty()) "" else "Slide $slideNo" },
                            subtitle = subtitle,
                            bullets = bullets,
                            lines = plainLines,
                            images = slideImgs,
                            bgColorArgb = slideBgMap[i] ?: masterBgArgb,
                            notes = notes,
                            isCoverSlide = slideNo == 1 && (subtitle.isNotBlank() || bullets.size <= 2),
                            widthPt = pptWidthPt,
                            heightPt = pptHeightPt
                        )
                    )
                }
            }
            // If Pictures stream had images that didn't link via pib (common in group/chart shapes), attach them cleanly!
            val unusedPics = pictures.indices.filter { it !in usedPicIndices }.map { pictures[it] }
            if (unusedPics.isNotEmpty() && out.isNotEmpty() && usedPicIndices.isEmpty()) {
                val perSlide = maxOf(1, (unusedPics.size + out.size - 1) / out.size).coerceAtMost(2)
                var picCursor = 0
                for (idx in out.indices) {
                    if (picCursor >= unusedPics.size) break
                    val take = unusedPics.subList(picCursor, min(picCursor + perSlide, unusedPics.size))
                    picCursor += take.size
                    out[idx] = out[idx].copy(images = out[idx].images + take)
                }
            }
        } else if (looseLines.isNotEmpty() || pictures.isNotEmpty()) {
            val uniq = looseLines.distinct()
            out.add(
                SlideData(
                    number = 1,
                    title = uniq.firstOrNull().orEmpty().ifBlank { "Slide 1" },
                    bullets = uniq.drop(1).map { SlideBullet(it, level = 0) },
                    lines = uniq.drop(1),
                    images = pictures.take(4)
                )
            )
        }
        out
    }.getOrDefault(emptyList())

    // ── 2. Legacy Word (.doc) Parser (Text + Tables + Embedded Images) ───────

    fun parseLegacyDoc(file: File, darkMode: Boolean = false): List<DocBlock> = runCatching {
        val ole = openOle2(file) ?: return@runCatching emptyList()
        val wordDoc = ole.readStream("WordDocument") ?: return@runCatching emptyList()
        if (wordDoc.size < 0x100) return@runCatching emptyList()

        val ident = u16(wordDoc, 0)
        val nFib = u16(wordDoc, 2)
        val flags = u16(wordDoc, 0x000A)
        if ((flags and 0x0100) != 0) {
            return@runCatching listOf(
                DocBlock("This Word document (.doc) is password-protected and cannot be opened without a password.", headingLevel = 2)
            )
        }

        val tableName = if ((flags and 0x0200) != 0) "1Table" else "0Table"
        val tableStream = ole.readStream(tableName)
            ?: ole.readStream(if (tableName == "1Table") "0Table" else "1Table")
        val dataStream = ole.readStream("Data")

        // Lazy fallback image carving: ONLY runs if exact PICF / DggInfo / ObjectPool finds 0 graphics (2x faster + half RAM!)
        var cachedFallbackImgs: List<Bitmap>? = null
        fun resolveFallbackImages(): List<Bitmap> {
            cachedFallbackImgs?.let { return it }
            val out = ArrayList<Bitmap>()
            dataStream?.let { ds ->
                if (ds.size >= 32) {
                    out.addAll(extractEscherBlips(ds, darkMode = darkMode))
                    if (out.isEmpty()) out.addAll(carveRawImages(ds))
                }
            }
            if (out.isEmpty() && wordDoc.size >= 512) {
                out.addAll(carveRawImages(wordDoc))
            }
            cachedFallbackImgs = out
            return out
        }

        val objectPool = ole.readObjectPool()

        // 100% Accurate Legacy .DOC Engine (STSH + ChpxFkp + PapxFkp + PlfLst/PlfLfo + PlcSpaMom + DggInfo + ObjectPool + Tables)
        if (ident == 0xA5EC && nFib >= 0x00C1 && tableStream != null) {
            val accurate = runCatching {
                DocLegacyAccurateEngine.parse(wordDoc, tableStream, dataStream, objectPool, ::resolveFallbackImages, darkMode)
            }.getOrDefault(emptyList())
            if (accurate.isNotEmpty()) return@runCatching accurate
        }

        val rawText: String = if (ident == 0xA5EC && nFib >= 0x00C1) {
            extractWord97PieceText(ole, wordDoc, flags)
        } else {
            ""
        }.ifBlank {
            extractWordFallbackText(wordDoc)
        }
        val fallbackImgs = resolveFallbackImages()
        if (rawText.isBlank() && fallbackImgs.isEmpty()) return@runCatching emptyList()
        buildDocBlocksFromWordText(rawText, fallbackImgs)
    }.getOrDefault(emptyList())

    private fun extractWord97PieceText(ole: Ole2Doc, wordDoc: ByteArray, flags: Int): String {
        val tableName = if ((flags and 0x0200) != 0) "1Table" else "0Table"
        val tableStream = ole.readStream(tableName)
            ?: ole.readStream(if (tableName == "1Table") "0Table" else "1Table")
            ?: return ""

        val ccpText = i32(wordDoc, 0x004C).takeIf { it in 1..20_000_000 } ?: Int.MAX_VALUE

        val csw = u16(wordDoc, 0x0020)
        val lwOff = 0x0022 + csw * 2
        val cslw = if (lwOff + 2 <= wordDoc.size) u16(wordDoc, lwOff) else 0
        val fcLcbCountOff = lwOff + 2 + cslw * 4
        val dynClxOff = if (csw in 10..40 && cslw in 10..40 && fcLcbCountOff + 2 + 34 * 8 <= wordDoc.size) {
            fcLcbCountOff + 2 + 33 * 8
        } else {
            0x01A2
        }

        var fcClx = i32(wordDoc, dynClxOff)
        var lcbClx = i32(wordDoc, dynClxOff + 4)
        if (fcClx < 0 || lcbClx <= 0 || fcClx + lcbClx > tableStream.size) {
            fcClx = i32(wordDoc, 0x01A2)
            lcbClx = i32(wordDoc, 0x01A6)
        }
        if (fcClx < 0 || lcbClx <= 4 || fcClx + lcbClx > tableStream.size) return ""

        var pos = fcClx
        val clxEnd = fcClx + lcbClx
        while (pos < clxEnd && tableStream[pos].toInt() == 0x01) {
            val gLen = u16(tableStream, pos + 1)
            pos += 3 + gLen
        }
        if (pos + 5 > clxEnd || tableStream[pos].toInt() != 0x02) return ""
        val pcdtLen = i32(tableStream, pos + 1).coerceIn(0, clxEnd - (pos + 5))
        val pcdtStart = pos + 5
        if (pcdtLen < 16) return ""

        val nPieces = (pcdtLen - 4) / 12
        if (nPieces <= 0) return ""
        val pcdBase = pcdtStart + (nPieces + 1) * 4
        val sb = StringBuilder(min(ccpText, 512_000))

        for (i in 0 until nPieces) {
            val cpStart = i32(tableStream, pcdtStart + i * 4)
            val cpEnd = i32(tableStream, pcdtStart + (i + 1) * 4)
            if (cpEnd <= cpStart) continue
            if (cpStart >= ccpText) break
            val takeChars = min(cpEnd, ccpText) - cpStart
            if (takeChars <= 0) break

            val fcRaw = i32(tableStream, pcdBase + i * 8 + 2)
            val isCompressed = (fcRaw and 0x40000000) != 0
            if (isCompressed) {
                val byteOff = (fcRaw and 0x3FFFFFFF) ushr 1
                if (byteOff in 0 until wordDoc.size) {
                    val avail = min(takeChars, wordDoc.size - byteOff)
                    sb.append(String(wordDoc, byteOff, avail, CP1252))
                }
            } else {
                val byteOff = fcRaw and 0x3FFFFFFF
                val byteLen = takeChars * 2
                if (byteOff in 0 until wordDoc.size) {
                    val avail = min(byteLen, wordDoc.size - byteOff) and 0x7FFFFFFE
                    sb.append(String(wordDoc, byteOff, avail, Charsets.UTF_16LE))
                }
            }
            if (sb.length >= 1_200_000) break
        }
        return sb.toString()
    }

    private fun extractWordFallbackText(wordDoc: ByteArray): String {
        val fcMin = i32(wordDoc, 0x0018).coerceIn(0, wordDoc.size)
        val fcMac = i32(wordDoc, 0x001C).coerceIn(fcMin, wordDoc.size)
        if (fcMac - fcMin >= 16) {
            val s = String(wordDoc, fcMin, min(fcMac - fcMin, 600_000), CP1252)
            val printable = s.count { it == '\r' || it == '\n' || it == '\t' || it.code in 32..126 }
            if (printable * 10 >= s.length * 7) return s
        }
        return ""
    }

    private fun stripWordFields(raw: String): String {
        val out = StringBuilder(raw.length)
        var fieldDepth = 0
        var inInstruction = false
        for (ch in raw) {
            when (ch.code) {
                0x13 -> { fieldDepth++; inInstruction = true }
                0x14 -> if (fieldDepth > 0) inInstruction = false
                0x15 -> {
                    if (fieldDepth > 0) fieldDepth--
                    if (fieldDepth == 0) inInstruction = false
                }
                else -> if (!inInstruction) out.append(ch)
            }
        }
        return out.toString()
    }

    private fun buildDocBlocksFromWordText(raw: String, images: List<Bitmap>): List<DocBlock> {
        val cleaned = stripWordFields(raw)
            .replace("\u000B", "\n")
            .replace("\u000C", "\r")
            .replace("\u0000", "")

        val blocks = ArrayList<DocBlock>()
        val pendingTableRows = ArrayList<List<String>>()
        val curRowCells = ArrayList<String>()
        val cellBuf = StringBuilder()
        var imgCursor = 0

        fun flushTableIfAny() {
            if (pendingTableRows.isNotEmpty()) {
                val maxCols = pendingTableRows.maxOfOrNull { it.size } ?: 1
                val norm = pendingTableRows.map { r ->
                    if (r.size < maxCols) r + List(maxCols - r.size) { "" } else r
                }
                blocks.add(DocBlock(text = "", tableRows = norm))
                pendingTableRows.clear()
            }
        }

        val paras = cleaned.split('\r')
        for (p in paras) {
            val picAnchors = p.count { it == '\u0001' || it == '\u0008' }
            if ('\u0007' in p) {
                // In MS-Word .doc, single \u0007 ends a cell and \u0007\u0007 ends a table row!
                val rowChunks = p.split("\u0007\u0007")
                for (rIdx in rowChunks.indices) {
                    val rc = rowChunks[rIdx]
                    val cells = rc.split('\u0007')
                    val lim = if (rIdx == rowChunks.lastIndex && rc.endsWith('\u0007')) cells.size - 1 else cells.size
                    for (cIdx in 0 until lim) {
                        val t = cells[cIdx].filter { it == '\n' || it == '\t' || it.code >= 32 }.trim()
                        curRowCells.add(t)
                    }
                    if (rIdx < rowChunks.lastIndex || p.endsWith("\u0007\u0007")) {
                        if (curRowCells.isNotEmpty() && curRowCells.any { it.isNotEmpty() }) {
                            pendingTableRows.add(curRowCells.toList())
                        }
                        curRowCells.clear()
                    }
                }
                continue
            }
            if (curRowCells.isNotEmpty()) {
                pendingTableRows.add(curRowCells.toList())
                curRowCells.clear()
            }
            flushTableIfAny()
            cellBuf.setLength(0)
            for (ch in p) {
                if (ch == '\n' || ch == '\t' || ch.code >= 32) cellBuf.append(ch)
            }
            val text = cellBuf.toString().trim()
            if (text.isNotEmpty()) {
                val numMatch = LIST_NUM_RE.find(text)
                val isBullet = numMatch == null && (text.startsWith("•") || text.startsWith("- ") || text.startsWith("▪") || text.startsWith(""))
                val marker = when {
                    numMatch != null -> numMatch.groupValues[1]
                    isBullet -> "•"
                    else -> null
                }
                val body = when {
                    numMatch != null -> numMatch.groupValues[2].trim()
                    isBullet -> text.trimStart('•', '▪', '', '-', ' ').trim().ifEmpty { text }
                    else -> text
                }
                val isFirstTitle = marker == null && blocks.isEmpty() && body.length in 3..90 && !body.endsWith(".")
                val isSubHeading = marker == null && !isFirstTitle && body.length in 3..68 &&
                    !body.endsWith(".") && !body.endsWith(",") && !body.contains('\n') &&
                    (body == body.uppercase(Locale.US) && body.any { it.isLetter() })
                val heading = when {
                    isFirstTitle -> 1
                    isSubHeading -> 2
                    else -> 0
                }
                blocks.add(
                    DocBlock(
                        text = body,
                        headingLevel = heading,
                        isBullet = marker != null,
                        listMarker = marker,
                        spaceBeforeDp = if (heading > 0) 10f else 0f,
                        spaceAfterDp = if (heading > 0) 5f else 7f
                    )
                )
            }
            // Place embedded images right at their Word `\u0001` / `\u0008` picture anchors!
            if (picAnchors > 0 && imgCursor < images.size) {
                val emit = min(picAnchors, images.size - imgCursor)
                repeat(emit) {
                    blocks.add(DocBlock(text = "", image = images[imgCursor++]))
                }
            }
        }
        if (curRowCells.isNotEmpty()) pendingTableRows.add(curRowCells.toList())
        flushTableIfAny()
        while (imgCursor < images.size) {
            blocks.add(DocBlock(text = "", image = images[imgCursor++]))
        }
        return blocks
    }

    // ── 3. Legacy Excel (.xls BIFF8) Parser ──────────────────────────────────

    private fun decodeRk(rk: Int): Double {
        val v = if ((rk and 2) != 0) {
            (rk shr 2).toDouble()
        } else {
            val bits = (rk and -4).toLong() shl 32
            java.lang.Double.longBitsToDouble(bits)
        }
        return if ((rk and 1) != 0) v / 100.0 else v
    }

    private fun formatNum(d: Double): String {
        if (d.isNaN() || d.isInfinite()) return ""
        val asLong = d.toLong()
        return if (d == asLong.toDouble() && d in -1e14..1e14) asLong.toString()
        else String.format(Locale.US, "%.4f", d).trimEnd('0').trimEnd('.')
    }

    fun parseLegacyXls(file: File): List<SheetData> = runCatching {
        val ole = openOle2(file) ?: return@runCatching emptyList()
        val wb = ole.readStream("Workbook") ?: ole.readStream("Book") ?: return@runCatching emptyList()
        if (wb.size < 8) return@runCatching emptyList()

        val sheetMeta = ArrayList<Pair<String, Int>>()
        val sst = ArrayList<String>()

        var pos = 0
        while (pos + 4 <= wb.size) {
            val recType = u16(wb, pos)
            val recLen = u16(wb, pos + 2)
            val body = pos + 4
            if (body + recLen > wb.size) break

            when (recType) {
                0x0085 -> {
                    if (recLen >= 8) {
                        val bofOff = i32(wb, body)
                        val cch = wb[body + 6].toInt() and 0xFF
                        val flags = wb[body + 7].toInt() and 0xFF
                        val isUtf16 = (flags and 0x01) != 0
                        val sOff = body + 8
                        val name = if (isUtf16) {
                            val bLen = min(cch * 2, body + recLen - sOff) and 0x7FFFFFFE
                            String(wb, sOff, bLen, Charsets.UTF_16LE)
                        } else {
                            val bLen = min(cch, body + recLen - sOff)
                            String(wb, sOff, bLen, CP1252)
                        }.trim()
                        sheetMeta.add((name.ifBlank { "Sheet ${sheetMeta.size + 1}" }) to bofOff)
                    }
                }
                0x00FC -> {
                    val chunks = ArrayList<Pair<Int, Int>>()
                    chunks.add(body to recLen)
                    var nextPos = body + recLen
                    while (nextPos + 4 <= wb.size && u16(wb, nextPos) == 0x003C) {
                        val cLen = u16(wb, nextPos + 2)
                        val cBody = nextPos + 4
                        if (cBody + cLen > wb.size) break
                        chunks.add(cBody to cLen)
                        nextPos = cBody + cLen
                    }
                    parseBiff8Sst(wb, chunks, sst)
                    pos = nextPos
                    continue
                }
                0x000A -> {
                    if (sheetMeta.isNotEmpty()) break
                }
            }
            pos = body + recLen
        }

        if (sheetMeta.isEmpty()) sheetMeta.add("Sheet 1" to 0)
        val sheets = ArrayList<SheetData>()

        for ((sName, startOff) in sheetMeta) {
            if (startOff < 0 || startOff + 4 > wb.size) continue
            val grid = HashMap<Int, HashMap<Int, String>>()
            var maxRow = -1
            var maxCol = -1
            var lastFormulaCell: Pair<Int, Int>? = null
            var p = startOff
            var started = false

            while (p + 4 <= wb.size) {
                val rType = u16(wb, p)
                val rLen = u16(wb, p + 2)
                val b = p + 4
                if (b + rLen > wb.size) break

                if (rType == 0x0809) started = true
                if (rType == 0x000A && started) break

                fun putCell(r: Int, c: Int, v: String) {
                    if (r !in 0..1999 || c !in 0..40) return
                    grid.getOrPut(r) { HashMap() }[c] = v
                    if (r > maxRow) maxRow = r
                    if (c > maxCol) maxCol = c
                }

                when (rType) {
                    0x00FD -> if (rLen >= 10) {
                        val r = u16(wb, b); val c = u16(wb, b + 2); val idx = i32(wb, b + 6)
                        sst.getOrNull(idx)?.let { putCell(r, c, it) }
                    }
                    0x0204 -> if (rLen >= 8) {
                        val r = u16(wb, b); val c = u16(wb, b + 2)
                        val cch = u16(wb, b + 6)
                        if (rLen >= 9) {
                            val isUtf16 = (wb[b + 8].toInt() and 1) != 0
                            val txt = if (isUtf16) String(wb, b + 9, min(cch * 2, rLen - 9) and 0x7FFFFFFE, Charsets.UTF_16LE)
                            else String(wb, b + 9, min(cch, rLen - 9), CP1252)
                            putCell(r, c, txt)
                        }
                    }
                    0x0203 -> if (rLen >= 14) {
                        val r = u16(wb, b); val c = u16(wb, b + 2)
                        val num = ByteBuffer.wrap(wb, b + 6, 8).order(ByteOrder.LITTLE_ENDIAN).double
                        putCell(r, c, formatNum(num))
                    }
                    0x027E -> if (rLen >= 10) {
                        val r = u16(wb, b); val c = u16(wb, b + 2)
                        putCell(r, c, formatNum(decodeRk(i32(wb, b + 6))))
                    }
                    0x00BD -> if (rLen >= 10) {
                        val r = u16(wb, b); val cFirst = u16(wb, b + 2)
                        val count = (rLen - 6) / 6
                        for (k in 0 until count) {
                            val rk = i32(wb, b + 4 + k * 6 + 2)
                            putCell(r, cFirst + k, formatNum(decodeRk(rk)))
                        }
                    }
                    0x0205 -> if (rLen >= 8) {
                        val r = u16(wb, b); val c = u16(wb, b + 2)
                        if (wb[b + 7].toInt() == 0) putCell(r, c, if (wb[b + 6].toInt() != 0) "TRUE" else "FALSE")
                    }
                    0x0006 -> if (rLen >= 14) {
                        val r = u16(wb, b); val c = u16(wb, b + 2)
                        val isSpecial = (wb[b + 12].toInt() and 0xFF) == 0xFF && (wb[b + 13].toInt() and 0xFF) == 0xFF
                        if (!isSpecial) {
                            val num = ByteBuffer.wrap(wb, b + 6, 8).order(ByteOrder.LITTLE_ENDIAN).double
                            putCell(r, c, formatNum(num))
                            lastFormulaCell = null
                        } else {
                            when (wb[b + 6].toInt() and 0xFF) {
                                0 -> lastFormulaCell = r to c
                                1 -> { putCell(r, c, if (wb[b + 8].toInt() != 0) "TRUE" else "FALSE"); lastFormulaCell = null }
                                else -> lastFormulaCell = null
                            }
                        }
                    }
                    0x0207 -> {
                        val target = lastFormulaCell
                        lastFormulaCell = null
                        if (target != null && rLen >= 3) {
                            val cch = u16(wb, b)
                            val isUtf16 = (wb[b + 2].toInt() and 1) != 0
                            val txt = if (isUtf16) String(wb, b + 3, min(cch * 2, rLen - 3) and 0x7FFFFFFE, Charsets.UTF_16LE)
                            else String(wb, b + 3, min(cch, rLen - 3), CP1252)
                            putCell(target.first, target.second, txt)
                        }
                    }
                    else -> lastFormulaCell = null
                }
                p = b + rLen
            }

            if (maxRow >= 0 && maxCol >= 0) {
                val rows = ArrayList<List<String>>()
                for (r in 0..maxRow) {
                    val rowMap = grid[r] ?: continue
                    val rowList = List(maxCol + 1) { c -> rowMap[c].orEmpty() }
                    if (rowList.any { it.isNotEmpty() }) rows.add(rowList)
                }
                if (rows.isNotEmpty()) sheets.add(SheetData(sName, rows))
            }
        }
        sheets
    }.getOrDefault(emptyList())

    private fun parseBiff8Sst(wb: ByteArray, chunks: List<Pair<Int, Int>>, out: MutableList<String>) {
        if (chunks.isEmpty() || chunks[0].second < 8) return
        val totalUnique = i32(wb, chunks[0].first + 4).coerceIn(0, 50_000)
        var cIdx = 0
        var off = chunks[0].first + 8
        var end = chunks[0].first + chunks[0].second

        fun advanceChunk(): Boolean {
            cIdx++
            if (cIdx >= chunks.size) return false
            off = chunks[cIdx].first
            end = off + chunks[cIdx].second
            return true
        }
        fun ensureBytes(need: Int): Boolean {
            if (off + need <= end) return true
            return advanceChunk() && off + need <= end
        }
        fun readU8(): Int {
            if (!ensureBytes(1)) return -1
            return wb[off++].toInt() and 0xFF
        }
        fun readU16(): Int {
            if (!ensureBytes(2)) return -1
            val v = u16(wb, off); off += 2; return v
        }
        fun readI32(): Int {
            if (!ensureBytes(4)) return 0
            val v = i32(wb, off); off += 4; return v
        }
        fun skipBytes(n: Int) {
            var rem = n
            while (rem > 0) {
                val avail = end - off
                if (avail >= rem) { off += rem; return }
                rem -= avail
                if (!advanceChunk()) return
            }
        }

        for (s in 0 until totalUnique) {
            val cch = readU16()
            if (cch < 0) break
            val grbit = readU8()
            if (grbit < 0) break
            var isUtf16 = (grbit and 0x01) != 0
            val hasRich = (grbit and 0x08) != 0
            val hasExt = (grbit and 0x04) != 0
            val rtRuns = if (hasRich) readU16().coerceAtLeast(0) else 0
            val extLen = if (hasExt) readI32().coerceAtLeast(0) else 0

            val sb = StringBuilder(min(cch, 1024))
            var remChars = cch
            while (remChars > 0) {
                if (off >= end) {
                    if (!advanceChunk()) break
                    if (off < end) {
                        val contFlag = wb[off++].toInt() and 0xFF
                        isUtf16 = (contFlag and 0x01) != 0
                    }
                }
                val availBytes = (end - off).coerceAtLeast(0)
                if (availBytes == 0) break
                val stepChars = if (isUtf16) min(remChars, availBytes / 2) else min(remChars, availBytes)
                if (stepChars <= 0) {
                    if (!advanceChunk()) break
                    continue
                }
                if (isUtf16) {
                    sb.append(String(wb, off, stepChars * 2, Charsets.UTF_16LE))
                    off += stepChars * 2
                } else {
                    sb.append(String(wb, off, stepChars, CP1252))
                    off += stepChars
                }
                remChars -= stepChars
            }
            if (rtRuns > 0) skipBytes(rtRuns * 4)
            if (extLen > 0) skipBytes(extLen)
            out.add(sb.toString())
        }
    }
}
