package com.aurex.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure-Kotlin OpenXML DrawingML Chart (`word/charts/chart*.xml` & `ppt/charts/chart*.xml`)
 * renderer supporting Bar/Column/Histogram (clustered & stacked), Line, Area, Pie/Doughnut,
 * and Scatter charts with gridlines, axes, series colors, and legend.
 */
internal object OfficeChartRenderer {

    private val xmlFactory: XmlPullParserFactory by lazy {
        XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
    }

    // Standard high-contrast Office / LibreOffice chart palette (matches Google Docs & Writer)
    private val DEFAULT_SERIES_COLORS = intArrayOf(
        0xFF004586.toInt(), // Deep Blue (Series 1)
        0xFFFF420E.toInt(), // Red-Orange (Series 2)
        0xFFFFD320.toInt(), // Golden Yellow (Series 3)
        0xFF579D1C.toInt(), // Green (Series 4)
        0xFF7E0021.toInt(), // Crimson (Series 5)
        0xFF83CAFF.toInt(), // Sky Blue (Series 6)
        0xFF314004.toInt(), // Olive (Series 7)
        0xFFAECF00.toInt()  // Lime (Series 8)
    )

    private data class ChartSeries(
        var name: String = "",
        var colorArgb: Int? = null,
        val categories: ArrayList<String> = ArrayList(),
        val values: ArrayList<Double> = ArrayList(),
        val xValues: ArrayList<Double> = ArrayList()
    )

    fun renderChartXml(
        zf: ZipFile,
        chartZipPath: String,
        schemeColors: Map<String, Int> = emptyMap(),
        widthPx: Int = if (PerfTier.low) 840 else 1120,
        heightPx: Int = if (PerfTier.low) 480 else 640,
        darkMode: Boolean = false
    ): Bitmap? = runCatching {
        val entry = zf.getEntry(chartZipPath)
            ?: zf.entries().toList().firstOrNull { it.name.equals(chartZipPath, ignoreCase = true) }
            ?: return@runCatching null
        val xml = zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
        renderFromXmlString(xml, schemeColors, widthPx, heightPx, darkMode)
    }.getOrNull()

    fun renderFromXmlString(
        xml: String,
        schemeColors: Map<String, Int> = emptyMap(),
        widthPx: Int = 1040,
        heightPx: Int = 600,
        darkMode: Boolean = false
    ): Bitmap? = runCatching {
        val xp = xmlFactory.newPullParser()
        xp.setInput(StringReader(xml))

        var chartKind = "bar" // bar, line, area, pie, doughnut, scatter
        var barDir = "col"    // col (vertical histogram/column) or bar (horizontal)
        var grouping = "clustered" // clustered, stacked, percentStacked
        var chartTitle = ""
        var hasLegend = false
        val seriesList = ArrayList<ChartSeries>()

        var inChartTitle = false
        var inSer = false
        var inTx = false
        var inCat = false
        var inVal = false
        var inXVal = false
        var inYVal = false
        var inSerSpPr = false
        var inSolidFill = false
        var inV = false
        var inT = false
        var curSer: ChartSeries? = null
        val titleBuf = StringBuilder()
        val valBuf = StringBuilder()

        var ev = xp.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    val tag = xp.name.substringAfter(':')
                    when (tag) {
                        "barChart", "bar3DChart" -> chartKind = "bar"
                        "lineChart", "line3DChart" -> chartKind = "line"
                        "areaChart", "area3DChart" -> chartKind = "area"
                        "pieChart", "pie3DChart" -> chartKind = "pie"
                        "doughnutChart" -> chartKind = "doughnut"
                        "scatterChart" -> chartKind = "scatter"
                        "barDir" -> xp.getAttributeValue(null, "val")?.lowercase(Locale.US)?.let { barDir = it }
                        "grouping" -> xp.getAttributeValue(null, "val")?.lowercase(Locale.US)?.let { grouping = it }
                        "legend" -> hasLegend = true
                        "title" -> if (!inSer && chartTitle.isEmpty()) { inChartTitle = true; titleBuf.setLength(0) }
                        "ser" -> {
                            inSer = true
                            curSer = ChartSeries()
                        }
                        "tx" -> if (inSer) inTx = true
                        "cat" -> if (inSer) inCat = true
                        "val" -> if (inSer) inVal = true
                        "xVal" -> if (inSer) inXVal = true
                        "yVal" -> if (inSer) inYVal = true
                        "spPr" -> if (inSer && !inTx && !inCat && !inVal) inSerSpPr = true
                        "solidFill" -> if (inSerSpPr) inSolidFill = true
                        "srgbClr" -> if (inSerSpPr && inSolidFill) {
                            parseHex(xp.getAttributeValue(null, "val"))?.let { curSer?.colorArgb = it }
                        }
                        "schemeClr" -> if (inSerSpPr && inSolidFill) {
                            val k = xp.getAttributeValue(null, "val")?.lowercase(Locale.US).orEmpty()
                            schemeColors[k]?.let { curSer?.colorArgb = it }
                        }
                        "v" -> if (inSer && (inTx || inCat || inVal || inXVal || inYVal)) {
                            inV = true
                            valBuf.setLength(0)
                        }
                        "t" -> if (inChartTitle) inT = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inV) valBuf.append(xp.text.orEmpty())
                    else if (inT && inChartTitle) titleBuf.append(xp.text.orEmpty())
                }
                XmlPullParser.END_TAG -> {
                    when (xp.name.substringAfter(':')) {
                        "t" -> inT = false
                        "title" -> if (inChartTitle) {
                            inChartTitle = false
                            val t = titleBuf.toString().trim()
                            if (t.isNotEmpty() && chartTitle.isEmpty()) chartTitle = t
                        }
                        "solidFill" -> inSolidFill = false
                        "spPr" -> { inSerSpPr = false; inSolidFill = false }
                        "v" -> if (inV) {
                            inV = false
                            val s = valBuf.toString().trim()
                            val cs = curSer
                            if (cs != null && s.isNotEmpty()) {
                                when {
                                    inTx && cs.name.isEmpty() -> cs.name = s
                                    inCat -> cs.categories.add(s)
                                    inXVal -> s.toDoubleOrNull()?.let { cs.xValues.add(it) }
                                    inVal || inYVal -> cs.values.add(s.toDoubleOrNull() ?: 0.0)
                                }
                            }
                        }
                        "tx" -> inTx = false
                        "cat" -> inCat = false
                        "val" -> inVal = false
                        "xVal" -> inXVal = false
                        "yVal" -> inYVal = false
                        "ser" -> if (inSer) {
                            inSer = false
                            curSer?.takeIf { it.values.isNotEmpty() }?.let { seriesList.add(it) }
                            curSer = null
                        }
                    }
                }
            }
            ev = xp.next()
        }

        if (seriesList.isEmpty()) return@runCatching null

        // Assign colors (explicit fill -> theme accents -> LibreOffice/Office default palette)
        val paletteColors = IntArray(seriesList.size) { i ->
            seriesList[i].colorArgb
                ?: schemeColors["accent${(i % 6) + 1}"]
                ?: DEFAULT_SERIES_COLORS[i % DEFAULT_SERIES_COLORS.size]
        }

        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        // Theme-optimized high-contrast inks for both Dark and Light modes
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (darkMode) 0x4894A3B8 else 0x4464748B
            strokeWidth = 2f
            style = Paint.Style.STROKE
        }
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (darkMode) 0xCC94A3B8.toInt() else 0xCC475569.toInt()
            strokeWidth = 2.4f
            style = Paint.Style.STROKE
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (darkMode) 0xFFE8EEF8.toInt() else 0xFF1E293B.toInt()
            textSize = heightPx * 0.040f
            isSubpixelText = true
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (darkMode) 0xFFF8FAFC.toInt() else 0xFF0F172A.toInt()
            textSize = heightPx * 0.054f
            isSubpixelText = true
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = max(4f, widthPx * 0.0055f)
        }

        val categories = seriesList.firstOrNull { it.categories.isNotEmpty() }?.categories.orEmpty()
        val catCount = maxOf(categories.size, seriesList.maxOf { it.values.size }).coerceAtLeast(1)

        val padTop = if (chartTitle.isNotEmpty()) heightPx * 0.13f else heightPx * 0.06f
        val padBottom = heightPx * 0.13f
        val padLeft = widthPx * 0.10f
        val isPieLike = chartKind == "pie" || chartKind == "doughnut"
        val showLegend = hasLegend || seriesList.size > 1 || (isPieLike && categories.isNotEmpty())
        val legendW = if (showLegend) widthPx * 0.15f else 0f
        val padRight = widthPx * 0.04f + legendW

        if (chartTitle.isNotEmpty()) {
            canvas.drawText(chartTitle, widthPx * 0.5f, heightPx * 0.085f, titlePaint)
        }

        val plot = RectF(padLeft, padTop, widthPx - padRight, heightPx - padBottom)

        when (chartKind) {
            "pie", "doughnut" -> {
                val vals = seriesList[0].values
                val total = vals.sumOf { abs(it) }.takeIf { it > 0.0 } ?: 1.0
                val dia = min(plot.width(), plot.height()) * 0.88f
                val cx = plot.centerX(); val cy = plot.centerY()
                val oval = RectF(cx - dia * 0.5f, cy - dia * 0.5f, cx + dia * 0.5f, cy + dia * 0.5f)
                var startAng = -90f
                vals.forEachIndexed { idx, v ->
                    val sweep = ((abs(v) / total) * 360.0).toFloat()
                    fillPaint.color = schemeColors["accent${(idx % 6) + 1}"] ?: DEFAULT_SERIES_COLORS[idx % DEFAULT_SERIES_COLORS.size]
                    canvas.drawArc(oval, startAng, sweep, true, fillPaint)
                    startAng += sweep
                }
                if (chartKind == "doughnut") {
                    fillPaint.color = Color.TRANSPARENT
                    val innerR = dia * 0.26f
                    val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
                    }
                    canvas.drawCircle(cx, cy, innerR, holePaint)
                }
            }
            else -> {
                val isStacked = grouping.contains("stacked", true)
                val isPct = grouping.contains("percent", true)
                var minVal = 0.0
                var maxVal = 0.0
                if (isPct) {
                    maxVal = 100.0
                } else if (isStacked) {
                    for (c in 0 until catCount) {
                        var posSum = 0.0; var negSum = 0.0
                        for (s in seriesList) {
                            val v = s.values.getOrElse(c) { 0.0 }
                            if (v >= 0.0) posSum += v else negSum += v
                        }
                        if (posSum > maxVal) maxVal = posSum
                        if (negSum < minVal) minVal = negSum
                    }
                } else {
                    for (s in seriesList) {
                        for (v in s.values) {
                            if (v > maxVal) maxVal = v
                            if (v < minVal) minVal = v
                        }
                    }
                }
                if (maxVal <= minVal) maxVal = minVal + 10.0
                val niceStep = niceTickStep((maxVal - minVal) / 5.0)
                val axisMax = ceil(maxVal / niceStep) * niceStep
                val axisMin = if (minVal < 0.0) floor(minVal / niceStep) * niceStep else 0.0
                val span = (axisMax - axisMin).coerceAtLeast(1e-6)

                if (chartKind == "bar" && barDir == "bar") {
                    // Horizontal Bar Chart
                    val steps = ((axisMax - axisMin) / niceStep).roundToInt().coerceIn(2, 8)
                    labelPaint.textAlign = Paint.Align.CENTER
                    for (k in 0..steps) {
                        val v = axisMin + k * niceStep
                        val x = plot.left + ((v - axisMin) / span).toFloat() * plot.width()
                        canvas.drawLine(x, plot.top, x, plot.bottom, gridPaint)
                        canvas.drawText(formatTick(v, isPct), x, plot.bottom + labelPaint.textSize * 1.3f, labelPaint)
                    }
                    val groupH = plot.height() / catCount
                    val barAreaH = groupH * 0.72f
                    val barH = if (isStacked) barAreaH else barAreaH / seriesList.size.coerceAtLeast(1)
                    val zeroX = plot.left + ((0.0 - axisMin) / span).toFloat() * plot.width()
                    for (c in 0 until catCount) {
                        val catTop = plot.top + c * groupH + (groupH - barAreaH) * 0.5f
                        var stackPos = 0.0
                        val catTot = if (isPct) seriesList.sumOf { abs(it.values.getOrElse(c) { 0.0 }) }.coerceAtLeast(1e-6) else 1.0
                        seriesList.forEachIndexed { sIdx, ser ->
                            val rawV = ser.values.getOrElse(c) { 0.0 }
                            val v = if (isPct) (abs(rawV) / catTot) * 100.0 else rawV
                            fillPaint.color = paletteColors[sIdx]
                            val x0 = if (isStacked) plot.left + ((stackPos - axisMin) / span).toFloat() * plot.width() else zeroX
                            val x1 = if (isStacked) plot.left + ((stackPos + v - axisMin) / span).toFloat() * plot.width()
                            else plot.left + ((v - axisMin) / span).toFloat() * plot.width()
                            if (isStacked) stackPos += v
                            val y0 = if (isStacked) catTop else catTop + sIdx * barH
                            canvas.drawRect(min(x0, x1), y0, max(x0, x1), y0 + barH * 0.92f, fillPaint)
                        }
                        val lbl = categories.getOrElse(c) { "" }
                        if (lbl.isNotEmpty()) {
                            labelPaint.textAlign = Paint.Align.RIGHT
                            canvas.drawText(lbl.take(10), plot.left - 10f, plot.top + (c + 0.5f) * groupH + labelPaint.textSize * 0.35f, labelPaint)
                        }
                    }
                    canvas.drawRect(plot, axisPaint)
                } else {
                    // Vertical Column / Histogram / Line / Area Chart
                    val steps = ((axisMax - axisMin) / niceStep).roundToInt().coerceIn(2, 8)
                    labelPaint.textAlign = Paint.Align.RIGHT
                    for (k in 0..steps) {
                        val v = axisMin + k * niceStep
                        val y = plot.bottom - ((v - axisMin) / span).toFloat() * plot.height()
                        canvas.drawLine(plot.left, y, plot.right, y, gridPaint)
                        canvas.drawText(formatTick(v, isPct), plot.left - 12f, y + labelPaint.textSize * 0.35f, labelPaint)
                    }
                    val zeroY = plot.bottom - ((0.0 - axisMin) / span).toFloat() * plot.height()
                    val groupW = plot.width() / catCount

                    when (chartKind) {
                        "scatter" -> {
                            var minX = Double.POSITIVE_INFINITY
                            var maxX = Double.NEGATIVE_INFINITY
                            for (ser in seriesList) {
                                ser.xValues.forEach { xv ->
                                    if (xv < minX) minX = xv
                                    if (xv > maxX) maxX = xv
                                }
                            }
                            val hasX = minX.isFinite() && maxX.isFinite() && maxX > minX
                            val xSpan = if (hasX) (maxX - minX) else max(1, catCount - 1).toDouble()
                            seriesList.forEachIndexed { sIdx, ser ->
                                fillPaint.color = paletteColors[sIdx]
                                val rDot = max(6f, widthPx * 0.0075f)
                                ser.values.forEachIndexed { i, yv ->
                                    val fracX = if (hasX && i < ser.xValues.size) ((ser.xValues[i] - minX) / xSpan) else (i.toDouble() / xSpan)
                                    val px = plot.left + fracX.toFloat().coerceIn(0f, 1f) * plot.width()
                                    val py = plot.bottom - ((yv - axisMin) / span).toFloat().coerceIn(0f, 1f) * plot.height()
                                    canvas.drawCircle(px, py, rDot, fillPaint)
                                }
                            }
                        }
                        "line", "area" -> {
                            seriesList.forEachIndexed { sIdx, ser ->
                                val col = paletteColors[sIdx]
                                val lineP = Path()
                                val areaP = Path()
                                ser.values.forEachIndexed { c, v ->
                                    val x = plot.left + (c + 0.5f) * groupW
                                    val y = plot.bottom - ((v - axisMin) / span).toFloat() * plot.height()
                                    if (c == 0) {
                                        lineP.moveTo(x, y)
                                        areaP.moveTo(x, zeroY)
                                        areaP.lineTo(x, y)
                                    } else {
                                        lineP.lineTo(x, y)
                                        areaP.lineTo(x, y)
                                    }
                                    if (c == ser.values.lastIndex) {
                                        areaP.lineTo(x, zeroY)
                                        areaP.close()
                                    }
                                }
                                if (chartKind == "area") {
                                    fillPaint.color = (0x44 shl 24) or (col and 0x00FFFFFF)
                                    canvas.drawPath(areaP, fillPaint)
                                }
                                linePaint.color = col
                                canvas.drawPath(lineP, linePaint)
                                fillPaint.color = col
                                ser.values.forEachIndexed { c, v ->
                                    val x = plot.left + (c + 0.5f) * groupW
                                    val y = plot.bottom - ((v - axisMin) / span).toFloat() * plot.height()
                                    canvas.drawCircle(x, y, max(5f, widthPx * 0.006f), fillPaint)
                                }
                            }
                        }
                        else -> {
                            // Vertical Column / Histogram bars
                            val barAreaW = groupW * 0.72f
                            val barW = if (isStacked) barAreaW else barAreaW / seriesList.size.coerceAtLeast(1)
                            for (c in 0 until catCount) {
                                val catLeft = plot.left + c * groupW + (groupW - barAreaW) * 0.5f
                                var stackPos = 0.0
                                val catTot = if (isPct) seriesList.sumOf { abs(it.values.getOrElse(c) { 0.0 }) }.coerceAtLeast(1e-6) else 1.0
                                seriesList.forEachIndexed { sIdx, ser ->
                                    val rawV = ser.values.getOrElse(c) { 0.0 }
                                    val v = if (isPct) (abs(rawV) / catTot) * 100.0 else rawV
                                    fillPaint.color = paletteColors[sIdx]
                                    val y0 = if (isStacked) plot.bottom - ((stackPos - axisMin) / span).toFloat() * plot.height() else zeroY
                                    val y1 = if (isStacked) plot.bottom - ((stackPos + v - axisMin) / span).toFloat() * plot.height()
                                    else plot.bottom - ((v - axisMin) / span).toFloat() * plot.height()
                                    if (isStacked) stackPos += v
                                    val x0 = if (isStacked) catLeft else catLeft + sIdx * barW
                                    canvas.drawRect(x0, min(y0, y1), x0 + barW * 0.94f, max(y0, y1), fillPaint)
                                }
                            }
                        }
                    }

                    // Category X-axis labels
                    if (categories.isNotEmpty()) {
                        labelPaint.textAlign = Paint.Align.CENTER
                        for (c in 0 until catCount) {
                            val lbl = categories.getOrElse(c) { "" }
                            if (lbl.isNotEmpty()) {
                                val x = plot.left + (c + 0.5f) * groupW
                                canvas.drawText(lbl.take(12), x, plot.bottom + labelPaint.textSize * 1.45f, labelPaint)
                            }
                        }
                    }
                    canvas.drawRect(plot, axisPaint)
                }
            }
        }

        // Right-side Legend Swatches (exact LibreOffice / Google Docs layout, including Pie/Doughnut slices)
        if (showLegend) {
            val legX = plot.right + widthPx * 0.025f
            val swatch = max(14f, heightPx * 0.028f)
            val rowGap = swatch * 1.85f
            labelPaint.textAlign = Paint.Align.LEFT
            labelPaint.textSize = heightPx * 0.032f
            if (isPieLike) {
                val sliceCount = min(seriesList[0].values.size, 8)
                val totalH = sliceCount * rowGap
                var curY = plot.centerY() - totalH * 0.5f
                for (idx in 0 until sliceCount) {
                    fillPaint.color = schemeColors["accent${(idx % 6) + 1}"] ?: DEFAULT_SERIES_COLORS[idx % DEFAULT_SERIES_COLORS.size]
                    canvas.drawRect(legX, curY, legX + swatch, curY + swatch, fillPaint)
                    val lbl = categories.getOrElse(idx) { "Slice ${idx + 1}" }
                    if (lbl.isNotBlank()) {
                        canvas.drawText(lbl.take(12), legX + swatch + 10f, curY + swatch * 0.85f, labelPaint)
                    }
                    curY += rowGap
                }
            } else {
                val totalH = seriesList.size * rowGap
                var curY = plot.centerY() - totalH * 0.5f
                seriesList.forEachIndexed { idx, ser ->
                    fillPaint.color = paletteColors[idx]
                    canvas.drawRect(legX, curY, legX + swatch, curY + swatch, fillPaint)
                    if (ser.name.isNotBlank()) {
                        canvas.drawText(ser.name.take(12), legX + swatch + 10f, curY + swatch * 0.85f, labelPaint)
                    }
                    curY += rowGap
                }
            }
        }

        bmp
    }.getOrNull()

    private fun parseHex(hex: String?): Int? {
        val c = hex?.trim()?.removePrefix("#") ?: return null
        if (c.length != 6) return null
        val rgb = c.toIntOrNull(16) ?: return null
        return (0xFF shl 24) or rgb
    }

    private fun niceTickStep(rough: Double): Double {
        if (rough <= 0.0 || !rough.isFinite()) return 1.0
        val exp = floor(log10(rough))
        val f = rough / 10.0.pow(exp)
        val niceF = when {
            f <= 1.0 -> 1.0
            f <= 2.0 -> 2.0
            f <= 5.0 -> 5.0
            else -> 10.0
        }
        return niceF * 10.0.pow(exp)
    }

    private fun formatTick(v: Double, isPct: Boolean): String {
        val s = if (abs(v - v.roundToInt()) < 1e-4) v.roundToInt().toString()
        else String.format(Locale.US, "%.1f", v)
        return if (isPct) "$s%" else s
    }
}
