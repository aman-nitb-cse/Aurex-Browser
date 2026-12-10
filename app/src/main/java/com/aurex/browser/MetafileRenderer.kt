package com.aurex.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin Windows Enhanced Metafile (EMF) and Windows Metafile (WMF) GDI vector renderer
 * for legacy Microsoft Office (.ppt / .doc / .xls) embedded charts, diagrams, and vector graphics.
 */
internal object MetafileRenderer {

    private val CP1252: Charset = runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)

    private fun u16(b: ByteArray, o: Int): Int =
        if (o < 0 || o + 2 > b.size) 0 else (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun i16(b: ByteArray, o: Int): Int = u16(b, o).toShort().toInt()

    private fun i32(b: ByteArray, o: Int): Int =
        if (o < 0 || o + 4 > b.size) 0
        else (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun u32(b: ByteArray, o: Int): Long = i32(b, o).toLong() and 0xFFFFFFFFL

    private fun f32(b: ByteArray, o: Int): Float = java.lang.Float.intBitsToFloat(i32(b, o))

    private fun rgbColor(b: ByteArray, o: Int): Int {
        if (o < 0 || o + 3 > b.size) return Color.BLACK
        return Color.rgb(b[o].toInt() and 0xFF, b[o + 1].toInt() and 0xFF, b[o + 2].toInt() and 0xFF)
    }

    /** Inflates an OfficeArt metafile BLIP body (`0xF01A` EMF or `0xF01B` WMF) and renders it onto a Bitmap. */
    fun decodeEscherMetafileBlip(
        stream: ByteArray,
        body: Int,
        recEnd: Int,
        recType: Int,
        inst: Int,
        maxDim: Int = if (PerfTier.low) 880 else 1280,
        darkMode: Boolean = false
    ): Bitmap? = runCatching {
        val hasSecondUid = (recType == 0xF01A && inst == 0x3D5) || (recType == 0xF01B && inst == 0x217)
        val uidBytes = if (hasSecondUid) 32 else 16
        val hdrStart = body + uidBytes
        // MetafileHeader is 34 bytes: cb(4) + rcBounds(16) + ptSize(8) + cbSave(4) + compression(1) + filter(1)
        if (hdrStart + 34 > recEnd) return@runCatching null
        val uncompressedSize = i32(stream, hdrStart).coerceIn(0, 16 * 1024 * 1024)
        val bLeft = i32(stream, hdrStart + 4)
        val bTop = i32(stream, hdrStart + 8)
        val bRight = i32(stream, hdrStart + 12)
        val bBottom = i32(stream, hdrStart + 16)
        val ptW = i32(stream, hdrStart + 20) // EMU
        val ptH = i32(stream, hdrStart + 24) // EMU
        val compression = stream[hdrStart + 32].toInt() and 0xFF
        val dataStart = hdrStart + 34
        if (dataStart >= recEnd) return@runCatching null

        val rawBytes: ByteArray = if (compression == 0) {
            inflateBytes(stream, dataStart, recEnd - dataStart, uncompressedSize) ?: return@runCatching null
        } else {
            stream.copyOfRange(dataStart, recEnd)
        }
        val aspect = if (ptW > 0 && ptH > 0) (ptW.toFloat() / ptH.toFloat()).coerceIn(0.2f, 5f) else 0f
        when (recType) {
            0xF01A -> renderEmf(rawBytes, maxDim, aspect, darkMode)
            0xF01B -> renderWmf(rawBytes, bLeft, bTop, bRight, bBottom, maxDim, aspect, darkMode)
            else -> null
        }
    }.getOrNull()

    private fun inflateBytes(src: ByteArray, off: Int, len: Int, hintSize: Int): ByteArray? = runCatching {
        val inf = Inflater()
        try {
            inf.setInput(src, off, len)
            val cap = min(max(hintSize, 4096), 16 * 1024 * 1024)
            val baos = ByteArrayOutputStream(min(cap, 262_144))
            val buf = ByteArray(16_384)
            var total = 0
            while (!inf.finished() && total < 16 * 1024 * 1024) {
                val n = inf.inflate(buf)
                if (n <= 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break
                } else {
                    baos.write(buf, 0, n)
                    total += n
                }
            }
            baos.toByteArray().takeIf { it.size >= 18 }
        } finally {
            inf.end()
        }
    }.getOrNull()

    private data class GdiPen(val style: Int, val width: Float, val color: Int)
    private data class GdiBrush(val style: Int, val color: Int)
    private data class GdiFont(val height: Float, val weight: Int, val italic: Boolean, val underline: Boolean, val name: String, val escapementTenths: Int = 0)

    private data class GdiState(
        var winOrgX: Float = 0f,
        var winOrgY: Float = 0f,
        var winExtX: Float = 1f,
        var winExtY: Float = 1f,
        var vpOrgX: Float = 0f,
        var vpOrgY: Float = 0f,
        var vpExtX: Float = 1f,
        var vpExtY: Float = 1f,
        var hasWinExt: Boolean = false,
        var hasVpExt: Boolean = false,
        var pen: GdiPen = GdiPen(0, 1f, Color.BLACK),
        var brush: GdiBrush = GdiBrush(0, Color.WHITE),
        var font: GdiFont = GdiFont(14f, 400, false, false, "sans-serif"),
        var textColor: Int = Color.BLACK,
        var bkColor: Int = Color.WHITE,
        var bkMode: Int = 1, // 1=TRANSPARENT, 2=OPAQUE
        var textAlign: Int = 0,
        var polyFillMode: Int = 1, // 1=ALTERNATE(EVEN_ODD), 2=WINDING
        var curX: Float = 0f,
        var curY: Float = 0f,
        var worldMatrix: Matrix = Matrix()
    ) {
        fun copyState(): GdiState = copy(worldMatrix = Matrix(worldMatrix))
    }

    private fun stockObject(idx: Int): Any? = when (idx) {
        0 -> GdiBrush(0, Color.WHITE)      // WHITE_BRUSH
        1 -> GdiBrush(0, Color.LTGRAY)     // LTGRAY_BRUSH
        2 -> GdiBrush(0, Color.GRAY)       // GRAY_BRUSH
        3 -> GdiBrush(0, Color.DKGRAY)     // DKGRAY_BRUSH
        4 -> GdiBrush(0, Color.BLACK)      // BLACK_BRUSH
        5 -> GdiBrush(1, Color.TRANSPARENT) // NULL_BRUSH / HOLLOW_BRUSH
        6 -> GdiPen(0, 1f, Color.WHITE)    // WHITE_PEN
        7 -> GdiPen(0, 1f, Color.BLACK)    // BLACK_PEN
        8 -> GdiPen(5, 0f, Color.TRANSPARENT) // NULL_PEN
        else -> null
    }

    private fun typefaceFor(font: GdiFont): Typeface {
        val low = font.name.lowercase()
        val base = when {
            low.contains("mono") || low.contains("courier") || low.contains("consola") -> Typeface.MONOSPACE
            (low.contains("serif") && !low.contains("sans")) || low.contains("times") || low.contains("georgia") || low.contains("cambria") -> Typeface.SERIF
            else -> Typeface.SANS_SERIF
        }
        val style = when {
            font.weight >= 600 && font.italic -> Typeface.BOLD_ITALIC
            font.weight >= 600 -> Typeface.BOLD
            font.italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        return Typeface.create(base, style)
    }

    private fun colorLuma(c: Int): Float =
        0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)

    private fun colorSat(c: Int): Int {
        val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
        return max(r, max(g, b)) - min(r, min(g, b))
    }

    private fun adaptMetafileTextColor(raw: Int, onDarkCanvas: Boolean): Int {
        val luma = colorLuma(raw)
        val sat = colorSat(raw)
        return if (onDarkCanvas) {
            when {
                luma < 125f && sat < 45 -> 0xFFEAF0FA.toInt() // Crisp bright off-white on dark background
                luma < 120f && sat >= 45 -> Color.rgb(
                    min(255, Color.red(raw) + 115),
                    min(255, Color.green(raw) + 115),
                    min(255, Color.blue(raw) + 115)
                )
                else -> raw
            }
        } else {
            when {
                luma > 185f && sat < 45 -> 0xFF1E293B.toInt() // Crisp dark slate on light background
                else -> raw
            }
        }
    }

    private fun adaptMetafileStrokeColor(raw: Int, onDarkCanvas: Boolean): Int {
        val luma = colorLuma(raw)
        val sat = colorSat(raw)
        return if (onDarkCanvas) {
            if (luma < 105f && sat < 36) 0xFF94A3B8.toInt() else raw
        } else {
            if (luma > 215f && sat < 30) 0xFF94A3B8.toInt() else raw
        }
    }

    private fun configureStrokePaint(paint: Paint, pen: GdiPen, scale: Float, onDarkCanvas: Boolean = false): Boolean {
        if ((pen.style and 0x0F) == 5) return false // PS_NULL
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.STROKE
        paint.color = adaptMetafileStrokeColor(pen.color, onDarkCanvas)
        val sw = max(1f, (if (pen.width <= 0f) 1f else pen.width) * scale)
        paint.strokeWidth = sw
        paint.strokeJoin = Paint.Join.MITER
        paint.strokeCap = Paint.Cap.BUTT
        when (pen.style and 0x0F) {
            1 -> paint.pathEffect = DashPathEffect(floatArrayOf(sw * 4f, sw * 2.5f), 0f)
            2 -> paint.pathEffect = DashPathEffect(floatArrayOf(sw * 1.5f, sw * 2f), 0f)
            3 -> paint.pathEffect = DashPathEffect(floatArrayOf(sw * 4f, sw * 2f, sw * 1.5f, sw * 2f), 0f)
            4 -> paint.pathEffect = DashPathEffect(floatArrayOf(sw * 4f, sw * 2f, sw * 1.5f, sw * 2f, sw * 1.5f, sw * 2f), 0f)
        }
        return true
    }

    private fun configureFillPaint(paint: Paint, brush: GdiBrush): Boolean {
        if (brush.style == 1) return false // BS_NULL / HOLLOW
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.color = brush.color
        return true
    }

    // ── EMF Renderer (32-bit Enhanced Metafile) ──────────────────────────────

    fun renderEmf(data: ByteArray, maxDim: Int = 1200, aspectOverride: Float = 0f, darkMode: Boolean = false): Bitmap? = runCatching {
        if (data.size < 88 || i32(data, 0) != 1) return@runCatching null
        val bLeft = i32(data, 8).toFloat()
        val bTop = i32(data, 12).toFloat()
        val bRight = i32(data, 16).toFloat()
        val bBottom = i32(data, 20).toFloat()
        val fLeft = i32(data, 24).toFloat()
        val fTop = i32(data, 28).toFloat()
        val fRight = i32(data, 32).toFloat()
        val fBottom = i32(data, 36).toFloat()

        var srcW = (bRight - bLeft).let { if (it > 1f) it else (fRight - fLeft).coerceAtLeast(100f) }
        var srcH = (bBottom - bTop).let { if (it > 1f) it else (fBottom - fTop).coerceAtLeast(100f) }
        val useBounds = (bRight - bLeft) > 1f && (bBottom - bTop) > 1f
        val origX = if (useBounds) bLeft else fLeft
        val origY = if (useBounds) bTop else fTop
        val effAspect = if (aspectOverride > 0.1f) aspectOverride else (srcW / srcH.coerceAtLeast(1f)).coerceIn(0.2f, 5f)
        val outW = if (effAspect >= 1f) maxDim else (maxDim * effAspect).roundToInt().coerceIn(64, maxDim)
        val outH = if (effAspect >= 1f) (maxDim / effAspect).roundToInt().coerceIn(64, maxDim) else maxDim

        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val baseSx = outW.toFloat() / srcW
        val baseSy = outH.toFloat() / srcH
        val avgBaseScale = (baseSx + baseSy) * 0.5f

        val st = GdiState()
        val dcStack = ArrayList<GdiState>()
        val objects = HashMap<Int, Any>()
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        var inPath = false
        val gdiPath = Path()
        val tmpPath = Path()
        val tmpRect = RectF()
        val tmpMatrix = Matrix()
        val ptBuf = FloatArray(2)
        val totalArea = (outW.toFloat() * outH.toFloat()).coerceAtLeast(1f)
        var hasLightCanvasBg = false
        val tmpBounds = RectF()
        fun trackFillBg(path: Path, brush: GdiBrush) {
            if (brush.style == 1) return
            path.computeBounds(tmpBounds, true)
            if (tmpBounds.width() * tmpBounds.height() >= totalArea * 0.55f) {
                val l = colorLuma(brush.color)
                if (l >= 200f) hasLightCanvasBg = true
                else if (l <= 80f) hasLightCanvasBg = false
            }
        }
        fun onDarkCanvas(): Boolean = darkMode && !hasLightCanvasBg

        fun mapPt(lx: Float, ly: Float): Pair<Float, Float> {
            ptBuf[0] = lx; ptBuf[1] = ly
            st.worldMatrix.mapPoints(ptBuf)
            var x = ptBuf[0]; var y = ptBuf[1]
            if (st.hasWinExt && abs(st.winExtX) > 0.001f && abs(st.winExtY) > 0.001f) {
                val vpEx = if (st.hasVpExt) st.vpExtX else srcW
                val vpEy = if (st.hasVpExt) st.vpExtY else srcH
                val vpOx = if (st.hasVpExt) st.vpOrgX else origX
                val vpOy = if (st.hasVpExt) st.vpOrgY else origY
                x = (x - st.winOrgX) * (vpEx / st.winExtX) + vpOx
                y = (y - st.winOrgY) * (vpEy / st.winExtY) + vpOy
            }
            return ((x - origX) * baseSx) to ((y - origY) * baseSy)
        }

        fun strokeScale(): Float {
            val wScale = if (st.hasWinExt && abs(st.winExtX) > 0.001f) {
                val vpEx = if (st.hasVpExt) st.vpExtX else srcW
                abs(vpEx / st.winExtX)
            } else 1f
            return avgBaseScale * wScale
        }

        fun drawFilledAndStroked(path: Path) {
            path.fillType = if (st.polyFillMode == 2) Path.FillType.WINDING else Path.FillType.EVEN_ODD
            if (configureFillPaint(fillPaint, st.brush)) {
                trackFillBg(path, st.brush)
                canvas.drawPath(path, fillPaint)
            }
            if (configureStrokePaint(strokePaint, st.pen, strokeScale(), onDarkCanvas())) canvas.drawPath(path, strokePaint)
        }

        var pos = 0
        var steps = 0
        while (pos + 8 <= data.size && steps++ < 60_000) {
            val recType = i32(data, pos)
            val recSize = i32(data, pos + 4)
            if (recSize < 8 || pos + recSize > data.size) break
            val b = pos + 8
            when (recType) {
                14 -> break // EMR_EOF
                9 -> if (recSize >= 16) { st.winExtX = i32(data, b).toFloat(); st.winExtY = i32(data, b + 4).toFloat(); st.hasWinExt = true }
                10 -> if (recSize >= 16) { st.winOrgX = i32(data, b).toFloat(); st.winOrgY = i32(data, b + 4).toFloat() }
                11 -> if (recSize >= 16) { st.vpExtX = i32(data, b).toFloat(); st.vpExtY = i32(data, b + 4).toFloat(); st.hasVpExt = true }
                12 -> if (recSize >= 16) { st.vpOrgX = i32(data, b).toFloat(); st.vpOrgY = i32(data, b + 4).toFloat() }
                18 -> if (recSize >= 12) st.bkMode = i32(data, b)
                19 -> if (recSize >= 12) st.polyFillMode = i32(data, b)
                22 -> if (recSize >= 12) st.textAlign = i32(data, b)
                24 -> if (recSize >= 12) st.textColor = rgbColor(data, b)
                25 -> if (recSize >= 12) st.bkColor = rgbColor(data, b)
                27 -> if (recSize >= 16) {
                    st.curX = i32(data, b).toFloat(); st.curY = i32(data, b + 4).toFloat()
                    if (inPath) { val (px, py) = mapPt(st.curX, st.curY); gdiPath.moveTo(px, py) }
                }
                33 -> if (dcStack.size < 32) dcStack.add(st.copyState()) // SAVEDC
                34 -> if (dcStack.isNotEmpty()) { // RESTOREDC
                    val rel = i32(data, b)
                    val idx = if (rel < 0) (dcStack.size + rel).coerceIn(0, dcStack.lastIndex) else (rel - 1).coerceIn(0, dcStack.lastIndex)
                    val restored = dcStack[idx]
                    while (dcStack.size > idx) dcStack.removeAt(dcStack.lastIndex)
                    st.winOrgX = restored.winOrgX; st.winOrgY = restored.winOrgY
                    st.winExtX = restored.winExtX; st.winExtY = restored.winExtY
                    st.vpOrgX = restored.vpOrgX; st.vpOrgY = restored.vpOrgY
                    st.vpExtX = restored.vpExtX; st.vpExtY = restored.vpExtY
                    st.hasWinExt = restored.hasWinExt; st.hasVpExt = restored.hasVpExt
                    st.pen = restored.pen; st.brush = restored.brush; st.font = restored.font
                    st.textColor = restored.textColor; st.bkColor = restored.bkColor
                    st.bkMode = restored.bkMode; st.textAlign = restored.textAlign
                    st.polyFillMode = restored.polyFillMode; st.curX = restored.curX; st.curY = restored.curY
                    st.worldMatrix = Matrix(restored.worldMatrix)
                }
                35 -> if (recSize >= 32) { // SETWORLDTRANSFORM
                    st.worldMatrix.setValues(floatArrayOf(f32(data, b), f32(data, b + 8), f32(data, b + 16), f32(data, b + 4), f32(data, b + 12), f32(data, b + 20), 0f, 0f, 1f))
                }
                36 -> if (recSize >= 36) { // MODIFYWORLDTRANSFORM
                    val mode = i32(data, b + 24)
                    if (mode == 1) st.worldMatrix.reset()
                    else {
                        tmpMatrix.setValues(floatArrayOf(f32(data, b), f32(data, b + 8), f32(data, b + 16), f32(data, b + 4), f32(data, b + 12), f32(data, b + 20), 0f, 0f, 1f))
                        if (mode == 2) st.worldMatrix.preConcat(tmpMatrix) else st.worldMatrix.postConcat(tmpMatrix)
                    }
                }
                37 -> if (recSize >= 12) { // SELECTOBJECT
                    val h = i32(data, b)
                    val obj = if ((h and 0x80000000.toInt()) != 0) stockObject(h and 0x7FFFFFFF) else objects[h]
                    when (obj) {
                        is GdiPen -> st.pen = obj
                        is GdiBrush -> st.brush = obj
                        is GdiFont -> st.font = obj
                    }
                }
                38 -> if (recSize >= 28) { // CREATEPEN
                    val h = i32(data, b)
                    objects[h] = GdiPen(i32(data, b + 4), i32(data, b + 8).toFloat(), rgbColor(data, b + 16))
                }
                95 -> if (recSize >= 52) { // EXTCREATEPEN
                    val h = i32(data, b)
                    val rawStyle = i32(data, b + 20)
                    val width = i32(data, b + 24).toFloat()
                    val brushStyle = i32(data, b + 28)
                    val col = rgbColor(data, b + 32)
                    val effStyle = if (brushStyle == 1) 5 else rawStyle
                    objects[h] = GdiPen(effStyle, width, col)
                }
                39 -> if (recSize >= 24) { // CREATEBRUSHINDIRECT
                    val h = i32(data, b)
                    objects[h] = GdiBrush(i32(data, b + 4), rgbColor(data, b + 8))
                }
                40 -> if (recSize >= 12) objects.remove(i32(data, b)) // DELETEOBJECT
                82 -> if (recSize >= 72) { // EXTCREATEFONTINDIRECTW
                    val h = i32(data, b)
                    val lfH = abs(i32(data, b + 4)).toFloat().coerceAtLeast(6f)
                    val esc = i32(data, b + 12)
                    val wt = i32(data, b + 20)
                    val italic = (data[b + 24].toInt() and 0xFF) != 0
                    val under = (data[b + 25].toInt() and 0xFF) != 0
                    val nameBytes = min(64, (pos + recSize) - (b + 32)).coerceAtLeast(0)
                    val name = if (nameBytes >= 2) String(data, b + 32, nameBytes and 0x7FFFFFFE, Charsets.UTF_16LE).substringBefore('\u0000') else "sans-serif"
                    objects[h] = GdiFont(lfH, wt, italic, under, name, esc)
                }
                42, 43, 44 -> if (recSize >= 24) { // ELLIPSE, RECTANGLE, ROUNDRECT
                    val (x0, y0) = mapPt(i32(data, b).toFloat(), i32(data, b + 4).toFloat())
                    val (x1, y1) = mapPt(i32(data, b + 8).toFloat(), i32(data, b + 12).toFloat())
                    tmpRect.set(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))
                    tmpPath.reset()
                    when (recType) {
                        42 -> tmpPath.addOval(tmpRect, Path.Direction.CW)
                        44 -> {
                            val rx = if (recSize >= 32) abs(i32(data, b + 16) * strokeScale() * 0.5f) else 4f
                            val ry = if (recSize >= 32) abs(i32(data, b + 20) * strokeScale() * 0.5f) else 4f
                            tmpPath.addRoundRect(tmpRect, rx, ry, Path.Direction.CW)
                        }
                        else -> tmpPath.addRect(tmpRect, Path.Direction.CW)
                    }
                    if (inPath) gdiPath.addPath(tmpPath) else drawFilledAndStroked(tmpPath)
                }
                54 -> if (recSize >= 16) { // LINETO
                    val nx = i32(data, b).toFloat(); val ny = i32(data, b + 4).toFloat()
                    val (x0, y0) = mapPt(st.curX, st.curY)
                    val (x1, y1) = mapPt(nx, ny)
                    st.curX = nx; st.curY = ny
                    if (inPath) { gdiPath.lineTo(x1, y1) }
                    else if (configureStrokePaint(strokePaint, st.pen, strokeScale(), onDarkCanvas())) {
                        canvas.drawLine(x0, y0, x1, y1, strokePaint)
                    }
                }
                3, 4, 86, 87 -> if (recSize >= 28) { // POLYGON, POLYLINE, POLYGON16, POLYLINE16
                    val is16 = recType == 86 || recType == 87
                    val isPoly = recType == 3 || recType == 86
                    val count = i32(data, b + 16).coerceIn(0, 8192)
                    val stride = if (is16) 4 else 8
                    if (count >= 2 && b + 20 + count * stride <= pos + recSize) {
                        tmpPath.reset()
                        for (k in 0 until count) {
                            val o = b + 20 + k * stride
                            val lx = (if (is16) i16(data, o) else i32(data, o)).toFloat()
                            val ly = (if (is16) i16(data, o + 2) else i32(data, o + 4)).toFloat()
                            val (px, py) = mapPt(lx, ly)
                            if (k == 0) tmpPath.moveTo(px, py) else tmpPath.lineTo(px, py)
                        }
                        if (isPoly) tmpPath.close()
                        if (inPath) gdiPath.addPath(tmpPath)
                        else if (isPoly) drawFilledAndStroked(tmpPath)
                        else if (configureStrokePaint(strokePaint, st.pen, strokeScale(), onDarkCanvas())) canvas.drawPath(tmpPath, strokePaint)
                    }
                }
                7, 8, 90, 91 -> if (recSize >= 32) { // POLYPOLYLINE, POLYPOLYGON, 16-bit variants
                    val is16 = recType == 90 || recType == 91
                    val isPoly = recType == 8 || recType == 91
                    val numPolys = i32(data, b + 16).coerceIn(0, 2048)
                    val stride = if (is16) 4 else 8
                    val countsOff = b + 24
                    var ptOff = countsOff + numPolys * 4
                    if (numPolys > 0 && ptOff <= pos + recSize) {
                        tmpPath.reset()
                        for (pi in 0 until numPolys) {
                            val cnt = i32(data, countsOff + pi * 4).coerceIn(0, 8192)
                            if (ptOff + cnt * stride > pos + recSize) break
                            for (k in 0 until cnt) {
                                val lx = (if (is16) i16(data, ptOff) else i32(data, ptOff)).toFloat()
                                val ly = (if (is16) i16(data, ptOff + 2) else i32(data, ptOff + 4)).toFloat()
                                ptOff += stride
                                val (px, py) = mapPt(lx, ly)
                                if (k == 0) tmpPath.moveTo(px, py) else tmpPath.lineTo(px, py)
                            }
                            if (isPoly && cnt >= 2) tmpPath.close()
                        }
                        if (inPath) gdiPath.addPath(tmpPath)
                        else if (isPoly) drawFilledAndStroked(tmpPath)
                        else if (configureStrokePaint(strokePaint, st.pen, strokeScale(), onDarkCanvas())) canvas.drawPath(tmpPath, strokePaint)
                    }
                }
                2, 5, 85, 88 -> if (recSize >= 28) { // POLYBEZIER / POLYBEZIERTO (32 & 16-bit)
                    val is16 = recType == 85 || recType == 88
                    val isTo = recType == 5 || recType == 88
                    val count = i32(data, b + 16).coerceIn(0, 8192)
                    val stride = if (is16) 4 else 8
                    if (count >= 3 && b + 20 + count * stride <= pos + recSize) {
                        val p = if (inPath) gdiPath else tmpPath.apply { reset() }
                        var idx = 0
                        if (!isTo) {
                            val lx = (if (is16) i16(data, b + 20) else i32(data, b + 20)).toFloat()
                            val ly = (if (is16) i16(data, b + 22) else i32(data, b + 24)).toFloat()
                            val (px, py) = mapPt(lx, ly)
                            p.moveTo(px, py); idx = 1
                        } else if (!inPath) {
                            val (px, py) = mapPt(st.curX, st.curY)
                            p.moveTo(px, py)
                        }
                        while (idx + 2 < count) {
                            fun rd(k: Int): Pair<Float, Float> {
                                val o = b + 20 + k * stride
                                val lx = (if (is16) i16(data, o) else i32(data, o)).toFloat()
                                val ly = (if (is16) i16(data, o + 2) else i32(data, o + 4)).toFloat()
                                return mapPt(lx, ly)
                            }
                            val (x1, y1) = rd(idx); val (x2, y2) = rd(idx + 1); val (x3, y3) = rd(idx + 2)
                            p.cubicTo(x1, y1, x2, y2, x3, y3)
                            idx += 3
                        }
                        if (!inPath && configureStrokePaint(strokePaint, st.pen, strokeScale(), onDarkCanvas())) canvas.drawPath(p, strokePaint)
                    }
                }
                59 -> { inPath = true; gdiPath.reset() } // BEGINPATH
                60 -> inPath = false // ENDPATH
                61 -> if (inPath) gdiPath.close() // CLOSEFIGURE
                62 -> { // FILLPATH
                    gdiPath.fillType = if (st.polyFillMode == 2) Path.FillType.WINDING else Path.FillType.EVEN_ODD
                    if (configureFillPaint(fillPaint, st.brush)) {
                        trackFillBg(gdiPath, st.brush)
                        canvas.drawPath(gdiPath, fillPaint)
                    }
                    gdiPath.reset()
                }
                63 -> { drawFilledAndStroked(gdiPath); gdiPath.reset() } // STROKEANDFILLPATH
                64 -> { // STROKEPATH
                    if (configureStrokePaint(strokePaint, st.pen, strokeScale(), onDarkCanvas())) canvas.drawPath(gdiPath, strokePaint)
                    gdiPath.reset()
                }
                83, 84 -> if (recSize >= 76) { // EXTTEXTOUTA / EXTTEXTOUTW
                    val refX = i32(data, b + 28).toFloat()
                    val refY = i32(data, b + 32).toFloat()
                    val nChars = i32(data, b + 36).coerceIn(0, 1024)
                    val offStr = i32(data, b + 40)
                    val strAbs = pos + offStr
                    val byteLen = if (recType == 84) nChars * 2 else nChars
                    if (nChars > 0 && strAbs >= b && strAbs + byteLen <= pos + recSize) {
                        val txt = if (recType == 84) String(data, strAbs, byteLen, Charsets.UTF_16LE) else String(data, strAbs, byteLen, CP1252)
                        val clean = txt.trimEnd('\u0000')
                        if (clean.isNotEmpty()) {
                            drawGdiText(canvas, textPaint, st, clean, refX, refY, ::mapPt, strokeScale(), onDarkCanvas())
                        }
                    }
                }
                81 -> if (recSize >= 80) { // STRETCHDIBITS
                    val dstX = i32(data, b + 16).toFloat()
                    val dstY = i32(data, b + 20).toFloat()
                    val dstW = i32(data, b + 64).toFloat()
                    val dstH = i32(data, b + 68).toFloat()
                    val offBmi = i32(data, b + 40)
                    val cbBmi = i32(data, b + 44)
                    val offBits = i32(data, b + 48)
                    val cbBits = i32(data, b + 52)
                    if (cbBmi > 0 && cbBits > 0 && pos + offBmi + cbBmi <= pos + recSize && pos + offBits + cbBits <= pos + recSize) {
                        val dib = ByteArray(cbBmi + cbBits)
                        System.arraycopy(data, pos + offBmi, dib, 0, cbBmi)
                        System.arraycopy(data, pos + offBits, dib, cbBmi, cbBits)
                        FileViewerEngine.decodeDibBytesBounded(dib, maxDim)?.let { sub ->
                            val (x0, y0) = mapPt(dstX, dstY)
                            val (x1, y1) = mapPt(dstX + dstW, dstY + dstH)
                            canvas.drawBitmap(sub, null, RectF(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1)), null)
                        }
                    }
                }
            }
            pos += recSize
        }
        bmp
    }.getOrNull()

    // ── WMF Renderer (16-bit Windows Metafile) ───────────────────────────────

    fun renderWmf(
        data: ByteArray,
        hintLeft: Int = 0,
        hintTop: Int = 0,
        hintRight: Int = 0,
        hintBottom: Int = 0,
        maxDim: Int = 1200,
        aspectOverride: Float = 0f,
        darkMode: Boolean = false
    ): Bitmap? = runCatching {
        if (data.size < 18) return@runCatching null
        var pos = 0
        var bLeft = hintLeft.toFloat(); var bTop = hintTop.toFloat()
        var bRight = hintRight.toFloat(); var bBottom = hintBottom.toFloat()
        // Optional Aldus Placeable Metafile Header (key = 0x9AC6CDD7)
        if (u32(data, 0) == 0x9AC6CDD7L && data.size >= 40) {
            bLeft = i16(data, 6).toFloat()
            bTop = i16(data, 8).toFloat()
            bRight = i16(data, 10).toFloat()
            bBottom = i16(data, 12).toFloat()
            pos = 22
        }
        val hdrWords = u16(data, pos + 2)
        if (hdrWords < 9 || pos + hdrWords * 2 > data.size) return@runCatching null
        val recStart = pos + hdrWords * 2

        // Pre-scan for SetWindowOrg / SetWindowExt if bounds are still missing
        var scanOrgX = bLeft; var scanOrgY = bTop
        var scanExtX = bRight - bLeft; var scanExtY = bBottom - bTop
        if (abs(scanExtX) < 1f || abs(scanExtY) < 1f) {
            var sp = recStart
            var k = 0
            while (sp + 6 <= data.size && k++ < 10_000) {
                val szW = u32(data, sp).toInt()
                val fn = u16(data, sp + 4)
                if (szW < 3 || sp + szW * 2 > data.size || fn == 0) break
                if (fn == 0x020B && szW >= 5) { scanOrgY = i16(data, sp + 6).toFloat(); scanOrgX = i16(data, sp + 8).toFloat() }
                if (fn == 0x020C && szW >= 5) { scanExtY = i16(data, sp + 6).toFloat(); scanExtX = i16(data, sp + 8).toFloat(); break }
                sp += szW * 2
            }
        }
        val srcW = abs(scanExtX).takeIf { it > 1f } ?: 1000f
        val srcH = abs(scanExtY).takeIf { it > 1f } ?: 750f
        val effAspect = if (aspectOverride > 0.1f) aspectOverride else (srcW / srcH).coerceIn(0.2f, 5f)
        val outW = if (effAspect >= 1f) maxDim else (maxDim * effAspect).roundToInt().coerceIn(64, maxDim)
        val outH = if (effAspect >= 1f) (maxDim / effAspect).roundToInt().coerceIn(64, maxDim) else maxDim

        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val st = GdiState(
            winOrgX = scanOrgX, winOrgY = scanOrgY,
            winExtX = if (abs(scanExtX) > 1f) scanExtX else srcW,
            winExtY = if (abs(scanExtY) > 1f) scanExtY else srcH,
            hasWinExt = true
        )
        val dcStack = ArrayList<GdiState>()
        val objSlots = ArrayList<Any?>(64)
        fun addWmfObj(o: Any) {
            val freeIdx = objSlots.indexOfFirst { it == null }
            if (freeIdx >= 0) objSlots[freeIdx] = o else objSlots.add(o)
        }

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val tmpPath = Path()
        val tmpRect = RectF()
        val totalArea = (outW.toFloat() * outH.toFloat()).coerceAtLeast(1f)
        var hasLightCanvasBg = false
        val tmpBounds = RectF()
        fun trackFillBg(path: Path, brush: GdiBrush) {
            if (brush.style == 1) return
            path.computeBounds(tmpBounds, true)
            if (tmpBounds.width() * tmpBounds.height() >= totalArea * 0.55f) {
                val l = colorLuma(brush.color)
                if (l >= 200f) hasLightCanvasBg = true
                else if (l <= 80f) hasLightCanvasBg = false
            }
        }
        fun onDarkCanvas(): Boolean = darkMode && !hasLightCanvasBg

        fun mapPt(lx: Float, ly: Float): Pair<Float, Float> {
            val wx = if (abs(st.winExtX) > 0.001f) st.winExtX else srcW
            val wy = if (abs(st.winExtY) > 0.001f) st.winExtY else srcH
            val px = if (wx > 0f) (lx - st.winOrgX) / wx * outW.toFloat() else outW.toFloat() - (lx - st.winOrgX) / (-wx) * outW.toFloat()
            val py = if (wy > 0f) (ly - st.winOrgY) / wy * outH.toFloat() else outH.toFloat() - (ly - st.winOrgY) / (-wy) * outH.toFloat()
            return px to py
        }

        fun curScale(): Float {
            val wx = abs(st.winExtX).takeIf { it > 0.001f } ?: srcW
            val wy = abs(st.winExtY).takeIf { it > 0.001f } ?: srcH
            return ((outW / wx) + (outH / wy)) * 0.5f
        }

        fun drawFilledAndStroked(path: Path) {
            path.fillType = if (st.polyFillMode == 2) Path.FillType.WINDING else Path.FillType.EVEN_ODD
            if (configureFillPaint(fillPaint, st.brush)) {
                trackFillBg(path, st.brush)
                canvas.drawPath(path, fillPaint)
            }
            if (configureStrokePaint(strokePaint, st.pen, curScale(), onDarkCanvas())) canvas.drawPath(path, strokePaint)
        }

        pos = recStart
        var steps = 0
        while (pos + 6 <= data.size && steps++ < 60_000) {
            val szWords = u32(data, pos).toInt()
            val fn = u16(data, pos + 4)
            if (szWords < 3 || pos + szWords * 2L > data.size.toLong() || fn == 0) break
            val b = pos + 6
            val recBytes = szWords * 2
            when (fn) {
                0x020B -> if (recBytes >= 10) { st.winOrgY = i16(data, b).toFloat(); st.winOrgX = i16(data, b + 2).toFloat() }
                0x020C -> if (recBytes >= 10) { st.winExtY = i16(data, b).toFloat(); st.winExtX = i16(data, b + 2).toFloat() }
                0x0102 -> if (recBytes >= 8) st.bkMode = u16(data, b)
                0x0106 -> if (recBytes >= 8) st.polyFillMode = u16(data, b)
                0x012E -> if (recBytes >= 8) st.textAlign = u16(data, b)
                0x0201 -> if (recBytes >= 10) st.bkColor = rgbColor(data, b)
                0x0209 -> if (recBytes >= 10) st.textColor = rgbColor(data, b)
                0x001E -> if (dcStack.size < 32) dcStack.add(st.copyState())
                0x0127 -> if (dcStack.isNotEmpty()) {
                    val restored = dcStack.removeAt(dcStack.lastIndex)
                    st.winOrgX = restored.winOrgX; st.winOrgY = restored.winOrgY
                    st.winExtX = restored.winExtX; st.winExtY = restored.winExtY
                    st.pen = restored.pen; st.brush = restored.brush; st.font = restored.font
                    st.textColor = restored.textColor; st.bkColor = restored.bkColor
                    st.bkMode = restored.bkMode; st.textAlign = restored.textAlign
                    st.polyFillMode = restored.polyFillMode; st.curX = restored.curX; st.curY = restored.curY
                }
                0x02FA -> if (recBytes >= 16) { // CreatePenIndirect
                    addWmfObj(GdiPen(u16(data, b), abs(i16(data, b + 2)).toFloat(), rgbColor(data, b + 6)))
                }
                0x02FC -> if (recBytes >= 14) { // CreateBrushIndirect
                    addWmfObj(GdiBrush(u16(data, b), rgbColor(data, b + 2)))
                }
                0x02FB -> if (recBytes >= 24) { // CreateFontIndirect
                    val lfH = abs(i16(data, b)).toFloat().coerceAtLeast(6f)
                    val esc = i16(data, b + 4)
                    val wt = u16(data, b + 8)
                    val italic = (data[b + 10].toInt() and 0xFF) != 0
                    val under = (data[b + 11].toInt() and 0xFF) != 0
                    val nameLen = min(32, (pos + recBytes) - (b + 18)).coerceAtLeast(0)
                    val name = if (nameLen > 0) String(data, b + 18, nameLen, CP1252).substringBefore('\u0000') else "sans-serif"
                    addWmfObj(GdiFont(lfH, wt, italic, under, name, esc))
                }
                0x012D -> if (recBytes >= 8) { // SelectObject
                    val idx = u16(data, b)
                    when (val obj = objSlots.getOrNull(idx)) {
                        is GdiPen -> st.pen = obj
                        is GdiBrush -> st.brush = obj
                        is GdiFont -> st.font = obj
                    }
                }
                0x01F0 -> if (recBytes >= 8) { // DeleteObject
                    val idx = u16(data, b)
                    if (idx in objSlots.indices) objSlots[idx] = null
                }
                0x06FF, 0x00F7, 0x01F9, 0x0142 -> addWmfObj(Unit) // CreateRegion / CreatePalette / PatternBrush slot reservation
                0x061D -> if (recBytes >= 18) { // PatBlt (solid fill rectangle)
                    val h = i16(data, b + 4).toFloat(); val w = i16(data, b + 6).toFloat()
                    val y = i16(data, b + 8).toFloat(); val x = i16(data, b + 10).toFloat()
                    val (x0, y0) = mapPt(x, y); val (x1, y1) = mapPt(x + w, y + h)
                    if (configureFillPaint(fillPaint, st.brush)) {
                        val rw = abs(x1 - x0); val rh = abs(y1 - y0)
                        if (rw * rh >= totalArea * 0.55f) {
                            val l = colorLuma(st.brush.color)
                            if (l >= 200f) hasLightCanvasBg = true else if (l <= 80f) hasLightCanvasBg = false
                        }
                        canvas.drawRect(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1), fillPaint)
                    }
                }
                0x0B41 -> if (recBytes >= 28) { // DIBStretchBlt
                    val dstH = i16(data, b + 12).toFloat(); val dstW = i16(data, b + 14).toFloat()
                    val dstY = i16(data, b + 16).toFloat(); val dstX = i16(data, b + 18).toFloat()
                    val dibOff = b + 20
                    if (dibOff + 40 < pos + recBytes) {
                        FileViewerEngine.decodeDibBytesBounded(data.copyOfRange(dibOff, pos + recBytes), maxDim)?.let { sub ->
                            val (x0, y0) = mapPt(dstX, dstY)
                            val (x1, y1) = mapPt(dstX + dstW, dstY + dstH)
                            canvas.drawBitmap(sub, null, RectF(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1)), null)
                        }
                    }
                }
                0x0214 -> if (recBytes >= 10) { st.curY = i16(data, b).toFloat(); st.curX = i16(data, b + 2).toFloat() }
                0x0213 -> if (recBytes >= 10) {
                    val ny = i16(data, b).toFloat(); val nx = i16(data, b + 2).toFloat()
                    val (x0, y0) = mapPt(st.curX, st.curY)
                    val (x1, y1) = mapPt(nx, ny)
                    st.curX = nx; st.curY = ny
                    if (configureStrokePaint(strokePaint, st.pen, curScale(), onDarkCanvas())) canvas.drawLine(x0, y0, x1, y1, strokePaint)
                }
                0x041B, 0x0418, 0x061C -> if (recBytes >= 14) { // Rectangle, Ellipse, RoundRect
                    val isRound = fn == 0x061C
                    val off = if (isRound) b + 4 else b
                    if (off + 8 <= pos + recBytes) {
                        val bottom = i16(data, off).toFloat(); val right = i16(data, off + 2).toFloat()
                        val top = i16(data, off + 4).toFloat(); val left = i16(data, off + 6).toFloat()
                        val (x0, y0) = mapPt(left, top)
                        val (x1, y1) = mapPt(right, bottom)
                        tmpRect.set(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))
                        tmpPath.reset()
                        when (fn) {
                            0x0418 -> tmpPath.addOval(tmpRect, Path.Direction.CW)
                            0x061C -> {
                                val ry = abs(i16(data, b) * curScale() * 0.5f)
                                val rx = abs(i16(data, b + 2) * curScale() * 0.5f)
                                tmpPath.addRoundRect(tmpRect, rx, ry, Path.Direction.CW)
                            }
                            else -> tmpPath.addRect(tmpRect, Path.Direction.CW)
                        }
                        drawFilledAndStroked(tmpPath)
                    }
                }
                0x0324, 0x0325 -> if (recBytes >= 10) { // Polygon, Polyline
                    val isPoly = fn == 0x0324
                    val cnt = u16(data, b).coerceIn(0, 8192)
                    if (cnt >= 2 && b + 2 + cnt * 4 <= pos + recBytes) {
                        tmpPath.reset()
                        for (k in 0 until cnt) {
                            val o = b + 2 + k * 4
                            val (px, py) = mapPt(i16(data, o).toFloat(), i16(data, o + 2).toFloat())
                            if (k == 0) tmpPath.moveTo(px, py) else tmpPath.lineTo(px, py)
                        }
                        if (isPoly) { tmpPath.close(); drawFilledAndStroked(tmpPath) }
                        else if (configureStrokePaint(strokePaint, st.pen, curScale(), onDarkCanvas())) canvas.drawPath(tmpPath, strokePaint)
                    }
                }
                0x0538 -> if (recBytes >= 10) { // PolyPolygon
                    val numPolys = u16(data, b).coerceIn(0, 2048)
                    val countsOff = b + 2
                    var ptOff = countsOff + numPolys * 2
                    if (numPolys > 0 && ptOff <= pos + recBytes) {
                        tmpPath.reset()
                        for (pi in 0 until numPolys) {
                            val cnt = u16(data, countsOff + pi * 2).coerceIn(0, 8192)
                            if (ptOff + cnt * 4 > pos + recBytes) break
                            for (k in 0 until cnt) {
                                val (px, py) = mapPt(i16(data, ptOff).toFloat(), i16(data, ptOff + 2).toFloat())
                                ptOff += 4
                                if (k == 0) tmpPath.moveTo(px, py) else tmpPath.lineTo(px, py)
                            }
                            if (cnt >= 2) tmpPath.close()
                        }
                        drawFilledAndStroked(tmpPath)
                    }
                }
                0x0521 -> if (recBytes >= 12) { // TextOut
                    val nChars = u16(data, b).coerceIn(0, 1024)
                    val padded = (nChars + 1) and 0xFFFE
                    if (b + 2 + padded + 4 <= pos + recBytes) {
                        val txt = String(data, b + 2, nChars, CP1252).trimEnd('\u0000')
                        val y = i16(data, b + 2 + padded).toFloat()
                        val x = i16(data, b + 2 + padded + 2).toFloat()
                        if (txt.isNotEmpty()) drawGdiText(canvas, textPaint, st, txt, x, y, ::mapPt, curScale(), onDarkCanvas())
                    }
                }
                0x0A32 -> if (recBytes >= 14) { // ExtTextOut
                    val y = i16(data, b).toFloat()
                    val x = i16(data, b + 2).toFloat()
                    val nChars = u16(data, b + 4).coerceIn(0, 1024)
                    val opts = u16(data, b + 6)
                    val hasRect = (opts and 0x0006) != 0
                    val strOff = b + 8 + if (hasRect) 8 else 0
                    if (nChars > 0 && strOff + nChars <= pos + recBytes) {
                        val txt = String(data, strOff, nChars, CP1252).trimEnd('\u0000')
                        if (txt.isNotEmpty()) drawGdiText(canvas, textPaint, st, txt, x, y, ::mapPt, curScale(), onDarkCanvas())
                    }
                }
                0x0F43 -> if (recBytes >= 30) { // StretchDIB
                    val dstH = i16(data, b + 12).toFloat()
                    val dstW = i16(data, b + 14).toFloat()
                    val dstY = i16(data, b + 16).toFloat()
                    val dstX = i16(data, b + 18).toFloat()
                    val dibOff = b + 20
                    if (dibOff + 40 < pos + recBytes) {
                        FileViewerEngine.decodeDibBytesBounded(data.copyOfRange(dibOff, pos + recBytes), maxDim)?.let { sub ->
                            val (x0, y0) = mapPt(dstX, dstY)
                            val (x1, y1) = mapPt(dstX + dstW, dstY + dstH)
                            canvas.drawBitmap(sub, null, RectF(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1)), null)
                        }
                    }
                }
            }
            pos += recBytes
        }
        bmp
    }.getOrNull()

    private fun drawGdiText(
        canvas: Canvas,
        paint: Paint,
        st: GdiState,
        txt: String,
        lx: Float,
        ly: Float,
        mapPt: (Float, Float) -> Pair<Float, Float>,
        scale: Float,
        onDarkCanvas: Boolean = false
    ) {
        val (px, py) = mapPt(lx, ly)
        paint.reset()
        paint.isAntiAlias = true
        paint.isSubpixelText = true
        paint.color = adaptMetafileTextColor(st.textColor, onDarkCanvas)
        paint.typeface = typefaceFor(st.font)
        paint.isUnderlineText = st.font.underline
        val textPx = (st.font.height * scale).coerceIn(14f, 220f)
        paint.textSize = textPx
        val hAlign = st.textAlign and 0x06
        paint.textAlign = when (hAlign) {
            0x06 -> Paint.Align.CENTER // TA_CENTER
            0x02 -> Paint.Align.RIGHT  // TA_RIGHT
            else -> Paint.Align.LEFT
        }
        val fm = paint.fontMetrics
        val vAlign = st.textAlign and 0x18
        val baselineY = when (vAlign) {
            0x18 -> py                 // TA_BASELINE
            0x08 -> py - fm.bottom     // TA_BOTTOM
            else -> py - fm.top        // TA_TOP
        }
        canvas.save()
        if (st.font.escapementTenths != 0) {
            canvas.rotate(-st.font.escapementTenths / 10f, px, py)
        }
        // Skip jarring opaque white patches behind text in Dark Mode so labels blend cleanly
        val drawBk = st.bkMode == 2 && !(onDarkCanvas && colorLuma(st.bkColor) > 195f && colorSat(st.bkColor) < 30)
        if (drawBk) {
            val tw = paint.measureText(txt)
            val left = when (paint.textAlign) {
                Paint.Align.CENTER -> px - tw * 0.5f
                Paint.Align.RIGHT -> px - tw
                else -> px
            }
            val savedColor = paint.color
            paint.style = Paint.Style.FILL
            paint.color = st.bkColor
            canvas.drawRect(left, baselineY + fm.top, left + tw, baselineY + fm.bottom, paint)
            paint.color = savedColor
        }
        canvas.drawText(txt, px, baselineY, paint)
        canvas.restore()
    }
}
