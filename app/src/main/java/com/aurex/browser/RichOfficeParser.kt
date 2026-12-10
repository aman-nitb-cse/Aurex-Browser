package com.aurex.browser

import android.graphics.Bitmap
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.min

/**
 * High-fidelity Office & Rich Document Parser Engine for Aurex Universal File Viewer:
 *  - DOCX: `theme1.xml` (major/minor fonts + color scheme) + `styles.xml` (docDefaults, default Normal style,
 *    character styles `<w:rStyle>`, `basedOn` chains) + `numbering.xml` + rich paragraphs (bold, italic, underline,
 *    strikethrough, exact font size, font family, color, highlight, superscript/subscript, caps, alignment, exact/auto
 *    line spacing, before/after spacing, left/right/first-line indents, paragraph shading, borders, page breaks,
 *    hyperlinks, images) + rich formatted table cells (`DocTableCell`).
 *  - RTF: full group-stack parser (`\fonttbl`, `\colortbl`, `\b`, `\i`, `\ul`, `\strike`, `\fs`, `\cf`, `\highlight`,
 *    `\ql/\qc/\qr/\qj`, `\sb/\sa/\sl`, `\li/\ri/\fi`, `\super/\sub`, `\caps`, `\page`, `\u` Unicode).
 *  - ODT: `styles.xml` + `content.xml` style resolution, nested `<text:span>`, headings, lists, tables, images.
 *  - PPTX & ODP: `theme1.xml` + `slideMaster1.xml` fallback background, per-run bold/italic/underline/strike/size/
 *    font-family/color/highlight/caps/vertAlign, exact alignment, `<a:buNone/>` vs `<a:buChar/>` vs `<a:buAutoNum/>`,
 *    paragraph spacing, rich slide tables, images, speaker notes.
 *  - XLSX & ODS: `xl/styles.xml` fonts (bold/italic/underline/strike/size/family/color), fills (cell background),
 *    alignments (`left`/`center`/`right`), `<cols>` proportional widths, shared strings, and ODS sheets.
 */
internal object RichOfficeParser {

    const val FONT_SANS = 0
    const val FONT_SERIF = 1
    const val FONT_MONO = 2
    const val FONT_CURSIVE = 3

    private val xmlFactory: XmlPullParserFactory by lazy {
        XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
    }
    private val HEADING_SPACE_RE = Regex("""heading\s*(\d)""", RegexOption.IGNORE_CASE)
    private val HEADING_ID_RE = Regex("""Heading(\d)""", RegexOption.IGNORE_CASE)
    private val RTF_FONT_ENTRY_RE = Regex("""\\f(\d+)([^;{}]+)""")
    private val RTF_CTRL_RE = Regex("""\\[a-zA-Z]+-?\d*\s?""")
    private val RTF_RED_RE = Regex("""\\red(\d+)""")
    private val RTF_GREEN_RE = Regex("""\\green(\d+)""")
    private val RTF_BLUE_RE = Regex("""\\blue(\d+)""")
    private val SLIDE_XML_RE = Regex("""ppt/slides/slide\d+\.xml""")
    private val DIGITS_RE = Regex("""(\d+)""")

    fun classifyFontFamily(fontName: String?): Int {
        val f = fontName?.trim()?.lowercase(Locale.US).orEmpty()
        if (f.isEmpty()) return FONT_SANS
        if (f.contains("mono") || f.contains("courier") || f.contains("consolas") || f.contains("menlo") ||
            f.contains("monaco") || f.contains("fira code") || f.contains("jetbrains") || f.contains("inconsolata") ||
            f.contains("cascadia") || f.contains("source code") || f.contains("lucida console") || f.contains("fixed")
        ) return FONT_MONO
        if (f.contains("comic") || f.contains("brush") || f.contains("script") || f.contains("cursive") ||
            f.contains("pacifico") || f.contains("lobster") || f.contains("handwriting") || f.contains("corsiva") ||
            f.contains("segoe print") || f.contains("bradley") || f.contains("dancing") || f.contains("caveat")
        ) return FONT_CURSIVE
        if ((f.contains("serif") && !f.contains("sans")) || f.contains("times") || f.contains("georgia") ||
            f.contains("cambria") || f.contains("garamond") || f.contains("palatino") || f.contains("book antiqua") ||
            f.contains("baskerville") || f.contains("century") || f.contains("didot") || f.contains("bodoni") ||
            f.contains("rockwell") || f.contains("merriweather") || f.contains("lora") || f.contains("playfair") ||
            f.contains("constantia") || f.contains("minion") || f.contains("charter") || f.contains("bookman")
        ) return FONT_SERIF
        return FONT_SANS
    }

    fun parseHexRgb(hex: String?): Int? {
        val clean = hex?.trim()?.removePrefix("#").orEmpty()
        return when (clean.length) {
            6 -> clean.toIntOrNull(16)?.let { (0xFF shl 24) or it }
            8 -> clean.substring(2).toIntOrNull(16)?.let { (0xFF shl 24) or it }
            else -> null
        }
    }

    private fun wordAttrVal(xp: XmlPullParser, name: String): String? =
        (0 until xp.attributeCount).firstOrNull {
            val an = xp.getAttributeName(it)
            an == name || an.endsWith(":$name")
        }?.let { xp.getAttributeValue(it) }

    private fun parseWordBoolAttr(xp: XmlPullParser): Boolean {
        val v = wordAttrVal(xp, "val")?.lowercase(Locale.US)
        return v == null || (v != "0" && v != "false" && v != "off")
    }

    private fun parseHighlightColor(name: String?): Int? = when (name?.trim()?.lowercase(Locale.US)) {
        "yellow" -> 0xFFFFEB3B.toInt()
        "green" -> 0xFF4CAF50.toInt()
        "cyan" -> 0xFF00BCD4.toInt()
        "magenta" -> 0xFFE91E63.toInt()
        "blue" -> 0xFF2196F3.toInt()
        "red" -> 0xFFF44336.toInt()
        "darkyellow" -> 0xFFC0A000.toInt()
        "darkgreen" -> 0xFF2E7D32.toInt()
        "darkcyan" -> 0xFF00838F.toInt()
        "darkmagenta" -> 0xFF8E24AA.toInt()
        "darkblue" -> 0xFF1565C0.toInt()
        "darkred" -> 0xFFC62828.toInt()
        "lightgray" -> 0xFFBDBDBD.toInt()
        "darkgray" -> 0xFF616161.toInt()
        else -> null
    }

    private fun parseAlignment(valStr: String?): Int? = when (valStr?.trim()?.lowercase(Locale.US)) {
        "left", "start", "l" -> 0
        "center", "ctr" -> 1
        "right", "end", "r" -> 2
        "both", "distribute", "justify", "just", "justlow" -> 3
        else -> null
    }

    /** OOXML `theme1.xml` font + color palette (works identically for Word & PowerPoint!). */
    private data class OfficeTheme(
        val majorFontFamily: Int = FONT_SANS,
        val minorFontFamily: Int = FONT_SANS,
        val schemeColors: Map<String, Int> = emptyMap()
    )

    private fun parseOfficeTheme(zf: ZipFile, themePath: String): OfficeTheme {
        val entry = zf.getEntry(themePath) ?: return OfficeTheme()
        var majorFam = FONT_SANS
        var minorFam = FONT_SANS
        val colors = HashMap<String, Int>()
        runCatching {
            val xml = zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))
            var inMajor = false
            var inMinor = false
            var curClrKey = ""
            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val tag = xp.name.substringAfter(':')
                        when (tag) {
                            "majorFont" -> inMajor = true
                            "minorFont" -> inMinor = true
                            "latin" -> {
                                val tf = xp.getAttributeValue(null, "typeface").orEmpty()
                                if (tf.isNotEmpty()) {
                                    if (inMajor) majorFam = classifyFontFamily(tf)
                                    else if (inMinor) minorFam = classifyFontFamily(tf)
                                }
                            }
                            "dk1", "lt1", "dk2", "lt2", "accent1", "accent2", "accent3",
                            "accent4", "accent5", "accent6", "hlink", "folHlink" -> curClrKey = tag
                            "srgbClr" -> if (curClrKey.isNotEmpty()) {
                                parseHexRgb(xp.getAttributeValue(null, "val"))?.let { colors[curClrKey] = it }
                            }
                            "sysClr" -> if (curClrKey.isNotEmpty() && curClrKey !in colors) {
                                parseHexRgb(xp.getAttributeValue(null, "lastClr"))?.let { colors[curClrKey] = it }
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> when (xp.name.substringAfter(':')) {
                        "majorFont" -> inMajor = false
                        "minorFont" -> inMinor = false
                        "dk1", "lt1", "dk2", "lt2", "accent1", "accent2", "accent3",
                        "accent4", "accent5", "accent6", "hlink", "folHlink" -> curClrKey = ""
                    }
                }
                ev = xp.next()
            }
        }
        // Standard Word/PPT scheme aliases
        colors["dk1"]?.let { colors["tx1"] = it; colors["text1"] = it; colors["dark1"] = it }
        colors["lt1"]?.let { colors["bg1"] = it; colors["background1"] = it; colors["light1"] = it }
        colors["dk2"]?.let { colors["tx2"] = it; colors["text2"] = it; colors["dark2"] = it }
        colors["lt2"]?.let { colors["bg2"] = it; colors["background2"] = it; colors["light2"] = it }
        return OfficeTheme(majorFam, minorFam, colors)
    }

    private fun mergeAdjacentSpans(spans: List<DocSpan>): List<DocSpan> {
        if (spans.size <= 1) return spans
        val out = ArrayList<DocSpan>(spans.size)
        for (sp in spans) {
            if (sp.text.isEmpty()) continue
            val last = out.lastOrNull()
            if (last != null && last.bold == sp.bold && last.italic == sp.italic &&
                last.underline == sp.underline && last.strike == sp.strike &&
                last.fontSizeSp == sp.fontSizeSp && last.colorArgb == sp.colorArgb &&
                last.highlightArgb == sp.highlightArgb && last.fontFamily == sp.fontFamily &&
                last.vertAlign == sp.vertAlign && last.allCaps == sp.allCaps
            ) {
                out[out.lastIndex] = last.copy(text = last.text + sp.text)
            } else {
                out.add(sp)
            }
        }
        return out
    }

    private fun trimBoundarySpans(rawSpans: List<DocSpan>): Pair<String, List<DocSpan>> {
        val list = rawSpans.toMutableList()
        while (list.isNotEmpty()) {
            val t0 = list[0].text.trimStart()
            if (t0.isEmpty()) list.removeAt(0)
            else { list[0] = list[0].copy(text = t0); break }
        }
        while (list.isNotEmpty()) {
            val lastI = list.lastIndex
            val tL = list[lastI].text.trimEnd()
            if (tL.isEmpty()) list.removeAt(lastI)
            else { list[lastI] = list[lastI].copy(text = tL); break }
        }
        val merged = mergeAdjacentSpans(list)
        return merged.joinToString("") { it.text } to merged
    }

    private fun toRoman(n: Int): String {
        val vals = intArrayOf(100, 90, 50, 40, 10, 9, 5, 4, 1)
        val syms = arrayOf("C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        var rem = n.coerceIn(1, 399)
        val sb = StringBuilder()
        for (i in vals.indices) {
            while (rem >= vals[i]) { sb.append(syms[i]); rem -= vals[i] }
        }
        return sb.toString()
    }

    private fun formatListCounter(fmt: String, count: Int, ilvl: Int): String = when (fmt) {
        "decimal", "decimalzero" -> "$count."
        "lowerletter" -> "${('a'.code + ((count - 1) % 26)).toChar()}."
        "upperletter" -> "${('A'.code + ((count - 1) % 26)).toChar()}."
        "lowerroman" -> "${toRoman(count).lowercase(Locale.US)}."
        "upperroman" -> "${toRoman(count)}."
        else -> when (ilvl % 3) { 0 -> "•"; 1 -> "◦"; else -> "▪" }
    }

    // =========================================================================
    // 1. RICH DOCX PARSER (Theme + Styles + Char Styles + Numbering + Rich Tables)
    // =========================================================================

    private class DocRunStyle(
        var bold: Boolean? = null,
        var italic: Boolean? = null,
        var underline: Boolean? = null,
        var strike: Boolean? = null,
        var fontSizeSp: Float? = null,
        var colorArgb: Int? = null,
        var highlightArgb: Int? = null,
        var fontFamily: Int? = null,
        var vertAlign: Int? = null,
        var allCaps: Boolean? = null
    ) {
        fun overlayWith(other: DocRunStyle): DocRunStyle = DocRunStyle(
            bold = other.bold ?: bold,
            italic = other.italic ?: italic,
            underline = other.underline ?: underline,
            strike = other.strike ?: strike,
            fontSizeSp = other.fontSizeSp ?: fontSizeSp,
            colorArgb = other.colorArgb ?: colorArgb,
            highlightArgb = other.highlightArgb ?: highlightArgb,
            fontFamily = other.fontFamily ?: fontFamily,
            vertAlign = other.vertAlign ?: vertAlign,
            allCaps = other.allCaps ?: allCaps
        )
    }

    private class DocParaStyle(
        var basedOn: String? = null,
        var name: String = "",
        var headingLevel: Int = 0,
        var alignment: Int? = null,
        var spaceBeforeDp: Float? = null,
        var spaceAfterDp: Float? = null,
        var lineHeightMult: Float? = null,
        var lineHeightExactSp: Float? = null,
        var indentLeftDp: Float? = null,
        var indentRightDp: Float? = null,
        var firstLineIndentDp: Float? = null,
        var bgColorArgb: Int? = null,
        var hasBottomBorder: Boolean = false,
        var numId: String? = null,
        var ilvl: Int? = null,
        var run: DocRunStyle = DocRunStyle()
    )

    private fun applyWordRprTag(xp: XmlPullParser, tag: String, target: DocRunStyle, theme: OfficeTheme) {
        when (tag) {
            "b" -> target.bold = parseWordBoolAttr(xp)
            "bCs" -> if (target.bold == null) target.bold = parseWordBoolAttr(xp)
            "i" -> target.italic = parseWordBoolAttr(xp)
            "iCs" -> if (target.italic == null) target.italic = parseWordBoolAttr(xp)
            "u" -> {
                val v = wordAttrVal(xp, "val")?.lowercase(Locale.US)
                target.underline = v == null || v != "none"
            }
            "strike", "dstrike" -> target.strike = parseWordBoolAttr(xp)
            "caps", "smallCaps" -> target.allCaps = parseWordBoolAttr(xp)
            "vertAlign" -> when (wordAttrVal(xp, "val")?.lowercase(Locale.US)) {
                "superscript" -> target.vertAlign = 1
                "subscript" -> target.vertAlign = -1
                "baseline" -> target.vertAlign = 0
            }
            "sz" -> {
                val halfPts = wordAttrVal(xp, "val")?.toFloatOrNull()
                if (halfPts != null && halfPts in 10f..144f) {
                    // Word 11pt (halfPts=22) -> 14.3sp; 12pt -> 15.6sp; 16pt -> 20.8sp; 24pt -> 31.2sp
                    target.fontSizeSp = (halfPts * 0.5f * 1.28f).coerceIn(10.5f, 38f)
                }
            }
            "color" -> {
                val v = wordAttrVal(xp, "val")
                val tc = wordAttrVal(xp, "themeColor")?.lowercase(Locale.US)
                if (!v.isNullOrEmpty() && !v.equals("auto", true)) {
                    parseHexRgb(v)?.let { target.colorArgb = it }
                } else if (!tc.isNullOrEmpty()) {
                    theme.schemeColors[tc]?.let { target.colorArgb = it }
                }
            }
            "highlight" -> parseHighlightColor(wordAttrVal(xp, "val"))?.let { target.highlightArgb = it }
            "shd" -> {
                val fill = wordAttrVal(xp, "fill")
                if (!fill.isNullOrEmpty() && !fill.equals("auto", true) && !fill.equals("clear", true)) {
                    parseHexRgb(fill)?.let { if (target.highlightArgb == null) target.highlightArgb = it }
                }
            }
            "rFonts" -> {
                val asciiTheme = wordAttrVal(xp, "asciiTheme") ?: wordAttrVal(xp, "hAnsiTheme")
                val explicit = wordAttrVal(xp, "ascii") ?: wordAttrVal(xp, "hAnsi") ?: wordAttrVal(xp, "cs")
                when {
                    !explicit.isNullOrBlank() -> target.fontFamily = classifyFontFamily(explicit)
                    !asciiTheme.isNullOrBlank() -> {
                        target.fontFamily = if (asciiTheme.startsWith("major", true)) theme.majorFontFamily else theme.minorFontFamily
                    }
                }
            }
        }
    }

    private fun applyWordPprTag(xp: XmlPullParser, tag: String, target: DocParaStyle, inPBdr: Boolean) {
        when (tag) {
            "jc" -> parseAlignment(wordAttrVal(xp, "val"))?.let { target.alignment = it }
            "spacing" -> {
                wordAttrVal(xp, "before")?.toFloatOrNull()?.let { target.spaceBeforeDp = (it / 20f).coerceIn(0f, 36f) }
                wordAttrVal(xp, "after")?.toFloatOrNull()?.let { target.spaceAfterDp = (it / 20f).coerceIn(0f, 32f) }
                val line = wordAttrVal(xp, "line")?.toFloatOrNull()
                val rule = wordAttrVal(xp, "lineRule").orEmpty().lowercase(Locale.US)
                if (line != null && line > 0f) {
                    if (rule == "exact" || rule == "atleast") {
                        target.lineHeightExactSp = (line / 20f * 1.28f).coerceIn(14f, 48f)
                    } else {
                        target.lineHeightMult = (line / 240f * 1.24f).coerceIn(1.18f, 2.2f)
                    }
                }
            }
            "ind" -> {
                val left = wordAttrVal(xp, "left")?.toFloatOrNull() ?: wordAttrVal(xp, "start")?.toFloatOrNull()
                if (left != null && left >= 0f) target.indentLeftDp = (left / 20f * 0.65f).coerceIn(0f, 64f)
                val right = wordAttrVal(xp, "right")?.toFloatOrNull() ?: wordAttrVal(xp, "end")?.toFloatOrNull()
                if (right != null && right >= 0f) target.indentRightDp = (right / 20f * 0.65f).coerceIn(0f, 52f)
                val first = wordAttrVal(xp, "firstLine")?.toFloatOrNull()
                if (first != null && first > 0f) target.firstLineIndentDp = (first / 20f * 0.65f).coerceIn(0f, 40f)
                val hanging = wordAttrVal(xp, "hanging")?.toFloatOrNull()
                if (hanging != null && hanging > 0f) target.firstLineIndentDp = 0f
            }
            "shd" -> {
                val fill = wordAttrVal(xp, "fill")
                if (!fill.isNullOrEmpty() && !fill.equals("auto", true) && !fill.equals("clear", true)) {
                    parseHexRgb(fill)?.let { target.bgColorArgb = it }
                }
            }
            "bottom" -> if (inPBdr) {
                val v = wordAttrVal(xp, "val")?.lowercase(Locale.US)
                if (v != null && v != "none" && v != "nil") target.hasBottomBorder = true
            }
            "outlineLvl" -> {
                val lvl = wordAttrVal(xp, "val")?.toIntOrNull()
                if (lvl != null && lvl in 0..2 && target.headingLevel == 0) target.headingLevel = lvl + 1
            }
        }
    }

    private class ParsedWordStyles(
        val defaultPara: DocParaStyle,
        val paraStyles: Map<String, DocParaStyle>,
        val charStyles: Map<String, DocRunStyle>
    )

    private fun parseDocxStyles(zf: ZipFile, theme: OfficeTheme): ParsedWordStyles {
        val docDefaults = DocParaStyle(
            spaceBeforeDp = 0f,
            spaceAfterDp = 6f,
            lineHeightMult = 1.44f,
            run = DocRunStyle(fontFamily = theme.minorFontFamily)
        )
        val rawPara = HashMap<String, DocParaStyle>()
        val rawChar = HashMap<String, Pair<String?, DocRunStyle>>()
        var defaultParaId: String? = null

        val entry = zf.getEntry("word/styles.xml")
        if (entry != null) {
            runCatching {
                val xml = zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val xp = xmlFactory.newPullParser()
                xp.setInput(StringReader(xml))
                var inDefaults = false
                var curId = ""
                var curType = ""
                var curPara: DocParaStyle? = null
                var curCharRun: DocRunStyle? = null
                var curCharBasedOn: String? = null
                var inPpr = false
                var inPBdr = false
                var inNumPr = false
                var inRpr = false
                var ev = xp.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    when (ev) {
                        XmlPullParser.START_TAG -> {
                            val tag = xp.name.substringAfter(':')
                            when (tag) {
                                "docDefaults" -> inDefaults = true
                                "style" -> {
                                    curId = wordAttrVal(xp, "styleId").orEmpty()
                                    curType = wordAttrVal(xp, "type").orEmpty().lowercase(Locale.US)
                                    val isDef = wordAttrVal(xp, "default") == "1" || wordAttrVal(xp, "default").equals("true", true)
                                    if (curType == "character") {
                                        curCharRun = if (curId.isNotEmpty()) DocRunStyle() else null
                                        curCharBasedOn = null
                                        curPara = null
                                    } else {
                                        curPara = if (curId.isNotEmpty()) DocParaStyle() else null
                                        curCharRun = null
                                        if (isDef && curId.isNotEmpty() && (curType.isEmpty() || curType == "paragraph")) {
                                            defaultParaId = curId
                                        }
                                    }
                                }
                                "name" -> curPara?.let { st ->
                                    val nm = wordAttrVal(xp, "val").orEmpty()
                                    st.name = nm
                                    val hm = HEADING_SPACE_RE.find(nm)
                                    if (hm != null) st.headingLevel = hm.groupValues[1].toIntOrNull()?.coerceIn(1, 3) ?: 1
                                    else if (nm.equals("Title", true)) st.headingLevel = 1
                                    else if (nm.equals("Subtitle", true)) st.headingLevel = 2
                                }
                                "basedOn" -> {
                                    val bVal = wordAttrVal(xp, "val")
                                    if (curPara != null) curPara.basedOn = bVal
                                    else curCharBasedOn = bVal
                                }
                                "pPr" -> inPpr = true
                                "pBdr" -> if (inPpr) inPBdr = true
                                "numPr" -> if (inPpr) inNumPr = true
                                "numId" -> if (inNumPr) curPara?.numId = wordAttrVal(xp, "val")
                                "ilvl" -> if (inNumPr) curPara?.ilvl = wordAttrVal(xp, "val")?.toIntOrNull()?.coerceIn(0, 4)
                                "rPr" -> inRpr = true
                                else -> when {
                                    inDefaults -> {
                                        if (inRpr) applyWordRprTag(xp, tag, docDefaults.run, theme)
                                        else if (inPpr) applyWordPprTag(xp, tag, docDefaults, inPBdr)
                                    }
                                    curCharRun != null && inRpr -> applyWordRprTag(xp, tag, curCharRun, theme)
                                    curPara != null -> {
                                        if (inRpr) applyWordRprTag(xp, tag, curPara.run, theme)
                                        else if (inPpr) applyWordPprTag(xp, tag, curPara, inPBdr)
                                    }
                                }
                            }
                        }
                        XmlPullParser.END_TAG -> when (xp.name.substringAfter(':')) {
                            "docDefaults" -> inDefaults = false
                            "pBdr" -> inPBdr = false
                            "numPr" -> inNumPr = false
                            "pPr" -> { inPpr = false; inPBdr = false; inNumPr = false }
                            "rPr" -> inRpr = false
                            "style" -> {
                                if (curId.isNotEmpty()) {
                                    curPara?.let { rawPara[curId] = it }
                                    curCharRun?.let { rawChar[curId] = curCharBasedOn to it }
                                }
                                curPara = null; curCharRun = null; curId = ""; curType = ""
                            }
                        }
                    }
                    ev = xp.next()
                }
            }
        }

        fun resolvePara(id: String, depth: Int = 0): DocParaStyle {
            val s = rawPara[id] ?: return docDefaults
            val parent = if (!s.basedOn.isNullOrEmpty() && depth < 8) resolvePara(s.basedOn.orEmpty(), depth + 1) else docDefaults
            return DocParaStyle(
                name = s.name.ifBlank { parent.name },
                headingLevel = if (s.headingLevel > 0) s.headingLevel else parent.headingLevel,
                alignment = s.alignment ?: parent.alignment,
                spaceBeforeDp = s.spaceBeforeDp ?: parent.spaceBeforeDp,
                spaceAfterDp = s.spaceAfterDp ?: parent.spaceAfterDp,
                lineHeightMult = s.lineHeightMult ?: parent.lineHeightMult,
                lineHeightExactSp = s.lineHeightExactSp ?: parent.lineHeightExactSp,
                indentLeftDp = s.indentLeftDp ?: parent.indentLeftDp,
                indentRightDp = s.indentRightDp ?: parent.indentRightDp,
                firstLineIndentDp = s.firstLineIndentDp ?: parent.firstLineIndentDp,
                bgColorArgb = s.bgColorArgb ?: parent.bgColorArgb,
                hasBottomBorder = s.hasBottomBorder || parent.hasBottomBorder,
                numId = s.numId ?: parent.numId,
                ilvl = s.ilvl ?: parent.ilvl,
                run = parent.run.overlayWith(s.run)
            )
        }

        fun resolveChar(id: String, depth: Int = 0): DocRunStyle {
            val pair = rawChar[id] ?: return DocRunStyle()
            val parent = if (!pair.first.isNullOrEmpty() && depth < 8) resolveChar(pair.first.orEmpty(), depth + 1) else DocRunStyle()
            return parent.overlayWith(pair.second)
        }

        val resolvedPara = HashMap<String, DocParaStyle>()
        rawPara.keys.forEach { k -> resolvedPara[k] = resolvePara(k) }
        val resolvedChar = HashMap<String, DocRunStyle>()
        rawChar.keys.forEach { k -> resolvedChar[k] = resolveChar(k) }

        val effectiveDefault = (defaultParaId ?: "Normal").let { resolvedPara[it] } ?: docDefaults
        return ParsedWordStyles(effectiveDefault, resolvedPara, resolvedChar)
    }

    private data class NumLevelDef(
        var fmt: String = "bullet",
        var indentLeftDp: Float = 0f
    )

    private fun parseDocxNumbering(zf: ZipFile): Map<String, Map<Int, NumLevelDef>> {
        val entry = zf.getEntry("word/numbering.xml") ?: return emptyMap()
        val abstractLevels = HashMap<String, MutableMap<Int, NumLevelDef>>()
        val numToAbstract = HashMap<String, String>()
        runCatching {
            val xml = zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))
            var curAbs = ""
            var curLvl = -1
            var curNum = ""
            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (xp.name.substringAfter(':')) {
                        "abstractNum" -> curAbs = wordAttrVal(xp, "abstractNumId").orEmpty()
                        "lvl" -> if (curAbs.isNotEmpty()) curLvl = wordAttrVal(xp, "ilvl")?.toIntOrNull() ?: 0
                        "numFmt" -> if (curAbs.isNotEmpty() && curLvl >= 0) {
                            val fmt = wordAttrVal(xp, "val").orEmpty().lowercase(Locale.US)
                            if (fmt.isNotEmpty()) {
                                abstractLevels.getOrPut(curAbs) { HashMap() }.getOrPut(curLvl) { NumLevelDef() }.fmt = fmt
                            }
                        }
                        "ind" -> if (curAbs.isNotEmpty() && curLvl >= 0) {
                            val leftTw = wordAttrVal(xp, "left")?.toFloatOrNull() ?: wordAttrVal(xp, "start")?.toFloatOrNull()
                            val hangTw = wordAttrVal(xp, "hanging")?.toFloatOrNull() ?: 0f
                            if (leftTw != null && leftTw > 0f) {
                                val effTw = (leftTw - hangTw).coerceAtLeast(leftTw * 0.45f)
                                abstractLevels.getOrPut(curAbs) { HashMap() }.getOrPut(curLvl) { NumLevelDef() }.indentLeftDp =
                                    (effTw / 20f * 0.65f).coerceIn(14f, 64f)
                            }
                        }
                        "num" -> curNum = wordAttrVal(xp, "numId").orEmpty()
                        "abstractNumId" -> if (curNum.isNotEmpty()) {
                            wordAttrVal(xp, "val")?.takeIf { it.isNotEmpty() }?.let { numToAbstract[curNum] = it }
                        }
                    }
                    XmlPullParser.END_TAG -> when (xp.name.substringAfter(':')) {
                        "abstractNum" -> { curAbs = ""; curLvl = -1 }
                        "lvl" -> curLvl = -1
                        "num" -> curNum = ""
                    }
                }
                ev = xp.next()
            }
        }
        val out = HashMap<String, Map<Int, NumLevelDef>>()
        numToAbstract.forEach { (numId, absId) ->
            abstractLevels[absId]?.let { out[numId] = it }
        }
        return out
    }

    fun parseDocxZip(
        zf: ZipFile,
        parseRels: (ZipFile, String) -> Map<String, String>,
        resolveTarget: (String, String) -> String,
        decodeImg: (ZipFile, String) -> Bitmap?,
        darkMode: Boolean = false
    ): List<DocBlock> {
        val wordEntry = zf.getEntry("word/document.xml") ?: return parseOdtZip(zf, decodeImg)
        val out = ArrayList<DocBlock>()
        val theme = parseOfficeTheme(zf, "word/theme/theme1.xml")
        val styles = parseDocxStyles(zf, theme)
        val numMap = parseDocxNumbering(zf)
        val listCounters = HashMap<String, Int>()
        val rels = parseRels(zf, "word/_rels/document.xml.rels")
        val imgCache = HashMap<String, Bitmap>()
        val pendingParaImages = ArrayList<Bitmap>()
        val pendingTblImages = ArrayList<Bitmap>()
        var decodedImgCount = 0
        val maxDocImages = if (PerfTier.low) 18 else 36

        fun loadRelImage(rid: String): Bitmap? {
            val tgt = rels[rid] ?: return null
            if (tgt.startsWith("http", true)) return null
            val zipPath = resolveTarget("word", tgt)
            imgCache[zipPath]?.let { return it }
            if (decodedImgCount >= maxDocImages) return null
            val bmp = decodeImg(zf, zipPath) ?: return null
            imgCache[zipPath] = bmp
            decodedImgCount++
            return bmp
        }

        val xml = zf.getInputStream(wordEntry).bufferedReader(Charsets.UTF_8).use { it.readText() }
        val xp = xmlFactory.newPullParser()
        xp.setInput(StringReader(xml))

        var inP = false
        var inPpr = false
        var inPBdr = false
        var inHyperlink = false
        var inR = false
        var inRpr = false
        var inT = false
        var tblDepth = 0
        var inRow = false
        var inCell = false
        var inTcPr = false
        var cellSpan = 1
        var cellBgArgb: Int? = null
        var cellAlign = 0
        var cellAlignSet = false

        var curParaStyle = DocParaStyle()
        var curStyleId = ""
        var hasNumPr = false
        var curNumId = ""
        var curIlvl = 0
        var hasPageBreak = false
        var curRunStyle = DocRunStyle()
        var curCharStyleId = ""
        val curRunText = StringBuilder()
        val curSpans = ArrayList<DocSpan>()
        val cellSpans = ArrayList<DocSpan>()
        val cellParaSpans = ArrayList<DocSpan>()
        val curRichRows = ArrayList<List<DocTableCell>>()
        val curRichRow = ArrayList<DocTableCell>()

        fun makeDocSpan(text: String, paraStyleId: String, paraRun: DocRunStyle, charStyleId: String, runStyle: DocRunStyle, hyperlink: Boolean): DocSpan {
            val baseStyle = styles.paraStyles[paraStyleId] ?: styles.defaultPara
            val charSt = if (charStyleId.isNotEmpty()) styles.charStyles[charStyleId] else null
            var eff = baseStyle.run.overlayWith(paraRun)
            if (charSt != null) eff = eff.overlayWith(charSt)
            eff = eff.overlayWith(runStyle)
            val ul = eff.underline ?: hyperlink
            val col = eff.colorArgb ?: if (hyperlink) (theme.schemeColors["hlink"] ?: 0xFF0A84FF.toInt()) else null
            return DocSpan(
                text = text,
                bold = eff.bold == true,
                italic = eff.italic == true,
                underline = ul,
                strike = eff.strike == true,
                fontSizeSp = eff.fontSizeSp,
                colorArgb = col,
                highlightArgb = eff.highlightArgb,
                fontFamily = eff.fontFamily ?: theme.minorFontFamily,
                vertAlign = eff.vertAlign ?: 0,
                allCaps = eff.allCaps == true
            )
        }

        fun flushRun() {
            val t = curRunText.toString()
            curRunText.setLength(0)
            if (t.isEmpty()) return
            val sp = makeDocSpan(t, curStyleId, curParaStyle.run, curCharStyleId, curRunStyle, inHyperlink)
            if (inCell) cellParaSpans.add(sp)
            else curSpans.add(sp)
        }

        val altChoiceMediaCounts = ArrayList<Int>()
        var skipFallbackDepth = 0
        var consecutiveBlanks = 0
        var ev = xp.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (skipFallbackDepth > 0) {
                if (ev == XmlPullParser.START_TAG) skipFallbackDepth++
                else if (ev == XmlPullParser.END_TAG) skipFallbackDepth--
                ev = xp.next()
                continue
            }
            when (ev) {
                XmlPullParser.START_TAG -> {
                    val tag = xp.name.substringAfter(':')
                    when (tag) {
                        "AlternateContent" -> altChoiceMediaCounts.add(0)
                        "Choice" -> if (altChoiceMediaCounts.isNotEmpty()) {
                            altChoiceMediaCounts[altChoiceMediaCounts.lastIndex] = pendingParaImages.size + pendingTblImages.size + out.size
                        }
                        "Fallback" -> if (altChoiceMediaCounts.isNotEmpty()) {
                            val before = altChoiceMediaCounts.last()
                            if (pendingParaImages.size + pendingTblImages.size + out.size > before) {
                                skipFallbackDepth = 1
                            }
                        }
                        "tbl" -> {
                            tblDepth++
                            if (tblDepth == 1) { curRichRows.clear(); pendingTblImages.clear() }
                        }
                        "tr" -> if (tblDepth == 1) { inRow = true; curRichRow.clear() }
                        "tc" -> if (tblDepth == 1 && inRow) {
                            inCell = true; inTcPr = false; cellSpan = 1; cellBgArgb = null
                            cellAlign = 0; cellAlignSet = false
                            cellSpans.clear(); cellParaSpans.clear()
                        }
                        "tcPr" -> if (tblDepth == 1 && inCell) inTcPr = true
                        "gridSpan" -> if (tblDepth == 1 && inTcPr) {
                            val v = wordAttrVal(xp, "val")?.toIntOrNull()
                            if (v != null && v in 2..12) cellSpan = v
                        }
                        "shd" -> when {
                            tblDepth == 1 && inTcPr -> {
                                val fill = wordAttrVal(xp, "fill")
                                if (!fill.isNullOrEmpty() && !fill.equals("auto", true) && !fill.equals("clear", true)) {
                                    parseHexRgb(fill)?.let { cellBgArgb = it }
                                }
                            }
                            inR && inRpr -> applyWordRprTag(xp, tag, curRunStyle, theme)
                            inP && inPpr && !inCell -> applyWordPprTag(xp, tag, curParaStyle, inPBdr)
                        }
                        "hyperlink" -> inHyperlink = true
                        "p" -> if (inCell) {
                            inP = true; inPpr = false; inR = false; inRpr = false
                            curParaStyle = DocParaStyle(); curStyleId = ""
                            cellParaSpans.clear(); curRunText.setLength(0)
                        } else if (tblDepth == 0) {
                            inP = true; inPpr = false; inPBdr = false; inR = false; inRpr = false
                            curParaStyle = DocParaStyle(); curStyleId = ""
                            hasNumPr = false; curNumId = ""; curIlvl = 0; hasPageBreak = false
                            curSpans.clear(); curRunText.setLength(0); pendingParaImages.clear()
                        }
                        "pPr" -> if (inP) inPpr = true
                        "pBdr" -> if (inP && inPpr && !inCell) inPBdr = true
                        "pStyle" -> if (inP && inPpr) {
                            val v = wordAttrVal(xp, "val").orEmpty()
                            curStyleId = v
                            val m = HEADING_ID_RE.find(v)
                            if (m != null) curParaStyle.headingLevel = m.groupValues[1].toIntOrNull()?.coerceIn(1, 3) ?: 1
                            else if (v.equals("Title", true)) curParaStyle.headingLevel = 1
                            else if (v.equals("Subtitle", true)) curParaStyle.headingLevel = 2
                        }
                        "numPr" -> if (inP && inPpr && !inCell) hasNumPr = true
                        "ilvl" -> if (inP && inPpr && hasNumPr) curIlvl = wordAttrVal(xp, "val")?.toIntOrNull()?.coerceIn(0, 4) ?: 0
                        "numId" -> if (inP && inPpr && hasNumPr) curNumId = wordAttrVal(xp, "val").orEmpty()
                        "r" -> if (inP) {
                            inR = true; inRpr = false
                            curRunStyle = DocRunStyle(); curCharStyleId = ""
                            curRunText.setLength(0)
                        }
                        "rPr" -> if (inR || inPpr) inRpr = true
                        "rStyle" -> if (inR && inRpr) curCharStyleId = wordAttrVal(xp, "val").orEmpty()
                        "t" -> if (inP && inR) inT = true
                        "blip", "imagedata" -> {
                            val rid = (0 until xp.attributeCount)
                                .firstOrNull {
                                    val an = xp.getAttributeName(it).substringAfter(':')
                                    an == "embed" || an == "id"
                                }
                                ?.let { xp.getAttributeValue(it) }.orEmpty()
                            if (rid.isNotEmpty()) {
                                loadRelImage(rid)?.let { bmp ->
                                    if (tblDepth > 0) pendingTblImages.add(bmp)
                                    else if (inP) pendingParaImages.add(bmp)
                                    else out.add(DocBlock(text = "", image = bmp))
                                }
                            }
                        }
                        "chart" -> {
                            val rid = (0 until xp.attributeCount)
                                .firstOrNull { xp.getAttributeName(it).substringAfter(':') == "id" }
                                ?.let { xp.getAttributeValue(it) }.orEmpty()
                            val tgt = if (rid.isNotEmpty()) rels[rid] else null
                            if (tgt != null) {
                                val chartPath = resolveTarget("word", tgt)
                                val bmp = imgCache[chartPath] ?: OfficeChartRenderer.renderChartXml(zf, chartPath, theme.schemeColors, darkMode = darkMode)?.also {
                                    imgCache[chartPath] = it
                                }
                                if (bmp != null) {
                                    if (tblDepth > 0) pendingTblImages.add(bmp)
                                    else if (inP) pendingParaImages.add(bmp)
                                    else out.add(DocBlock(text = "", image = bmp))
                                }
                            }
                        }
                        "tab" -> if (inR) curRunText.append(if (inCell) " " else "    ")
                        "br" -> {
                            val brType = wordAttrVal(xp, "type")?.lowercase(Locale.US)
                            if (brType == "page" && tblDepth == 0) hasPageBreak = true
                            else if (inR) curRunText.append("\n")
                        }
                        else -> if (inP) {
                            if (inR && inRpr) applyWordRprTag(xp, tag, curRunStyle, theme)
                            else if (inPpr && inRpr) applyWordRprTag(xp, tag, curParaStyle.run, theme)
                            else if (inPpr) applyWordPprTag(xp, tag, curParaStyle, inPBdr)
                        }
                    }
                }
                XmlPullParser.TEXT -> if (inT && inR) {
                    curRunText.append(xp.text.orEmpty())
                }
                XmlPullParser.END_TAG -> {
                    val tag = xp.name.substringAfter(':')
                    when (tag) {
                        "AlternateContent" -> if (altChoiceMediaCounts.isNotEmpty()) altChoiceMediaCounts.removeAt(altChoiceMediaCounts.lastIndex)
                        "t" -> inT = false
                        "rPr" -> inRpr = false
                        "r" -> if (inR) { flushRun(); inR = false }
                        "hyperlink" -> inHyperlink = false
                        "pBdr" -> inPBdr = false
                        "pPr" -> { inPpr = false; inPBdr = false }
                        "tcPr" -> inTcPr = false
                        "p" -> if (inCell) {
                            if (inR) { flushRun(); inR = false }
                            inP = false
                            val (pTxt, pSpans) = trimBoundarySpans(cellParaSpans)
                            if (pTxt.isNotEmpty()) {
                                if (!cellAlignSet) {
                                    val st = styles.paraStyles[curStyleId] ?: styles.defaultPara
                                    cellAlign = curParaStyle.alignment ?: st.alignment ?: 0
                                    cellAlignSet = true
                                }
                                if (cellSpans.isNotEmpty()) {
                                    cellSpans.add(DocSpan("\n"))
                                }
                                cellSpans.addAll(pSpans)
                            }
                            cellParaSpans.clear()
                        } else if (inP && tblDepth == 0) {
                            if (inR) { flushRun(); inR = false }
                            inP = false
                            val (finalText, finalSpans) = trimBoundarySpans(curSpans)
                            if (finalText.isNotEmpty()) {
                                consecutiveBlanks = 0
                                val st = styles.paraStyles[curStyleId] ?: styles.defaultPara
                                val hLvl = if (curParaStyle.headingLevel > 0) curParaStyle.headingLevel else st.headingLevel
                                val align = curParaStyle.alignment ?: st.alignment ?: 0
                                val spBefore = curParaStyle.spaceBeforeDp ?: st.spaceBeforeDp ?: (if (hLvl > 0) 10f else 0f)
                                val spAfter = curParaStyle.spaceAfterDp ?: st.spaceAfterDp ?: (if (hLvl > 0) 5f else 6f)
                                val lhMult = curParaStyle.lineHeightMult ?: st.lineHeightMult ?: 1.44f
                                val lhExact = curParaStyle.lineHeightExactSp ?: st.lineHeightExactSp
                                var indentL = curParaStyle.indentLeftDp ?: st.indentLeftDp ?: 0f
                                val indentR = curParaStyle.indentRightDp ?: st.indentRightDp ?: 0f
                                val firstInd = curParaStyle.firstLineIndentDp ?: st.firstLineIndentDp ?: 0f
                                val pBg = curParaStyle.bgColorArgb ?: st.bgColorArgb
                                val hasBotBdr = curParaStyle.hasBottomBorder || st.hasBottomBorder

                                val effNumId = if (hasNumPr) curNumId else st.numId.orEmpty()
                                val effIlvl = if (hasNumPr) curIlvl else (st.ilvl ?: 0)
                                var marker: String? = null
                                val isList = effNumId.isNotEmpty() && effNumId != "0" && hLvl == 0
                                if (isList) {
                                    val lvlDef = numMap[effNumId]?.get(effIlvl)
                                    val fmt = lvlDef?.fmt ?: "bullet"
                                    if (fmt == "bullet" || fmt == "none") {
                                        marker = if (fmt == "none") null else when (effIlvl % 3) { 0 -> "•"; 1 -> "◦"; else -> "▪" }
                                    } else {
                                        val key = "$effNumId:$effIlvl"
                                        val nextCnt = (listCounters[key] ?: 0) + 1
                                        listCounters[key] = nextCnt
                                        marker = formatListCounter(fmt, nextCnt, effIlvl)
                                    }
                                    val defInd = lvlDef?.indentLeftDp?.takeIf { it > 0f } ?: (18f + effIlvl * 18f)
                                    indentL = maxOf(indentL, defInd.coerceAtMost(64f))
                                }

                                out.add(
                                    DocBlock(
                                        text = finalText,
                                        spans = finalSpans,
                                        headingLevel = hLvl,
                                        isBullet = marker != null,
                                        listMarker = marker,
                                        alignment = align,
                                        indentLeftDp = indentL,
                                        indentRightDp = indentR,
                                        firstLineIndentDp = firstInd,
                                        spaceBeforeDp = spBefore,
                                        spaceAfterDp = spAfter,
                                        lineHeightMult = lhMult,
                                        lineHeightExactSp = lhExact,
                                        bgColorArgb = pBg,
                                        hasBottomBorder = hasBotBdr
                                    )
                                )
                            } else if (pendingParaImages.isEmpty() && out.isNotEmpty() && consecutiveBlanks < 2 && !hasPageBreak) {
                                // Preserve intentional blank spacing paragraphs (capped at 2 consecutive)
                                consecutiveBlanks++
                                out.add(DocBlock(text = "", isBlankSpacer = true, spaceAfterDp = 10f))
                            }
                            pendingParaImages.forEach { bmp ->
                                consecutiveBlanks = 0
                                out.add(DocBlock(text = "", image = bmp, spaceBeforeDp = 4f, spaceAfterDp = 8f))
                            }
                            pendingParaImages.clear()
                            if (hasPageBreak && out.isNotEmpty()) {
                                consecutiveBlanks = 0
                                out.add(DocBlock(text = "", isPageBreak = true, spaceBeforeDp = 6f, spaceAfterDp = 6f))
                            }
                        }
                        "tc" -> if (tblDepth == 1 && inCell) {
                            val (cTxt, cSpans) = trimBoundarySpans(cellSpans)
                            inCell = false
                            curRichRow.add(
                                DocTableCell(
                                    text = cTxt,
                                    spans = cSpans,
                                    alignment = cellAlign,
                                    bgColorArgb = cellBgArgb,
                                    colSpan = cellSpan
                                )
                            )
                            if (cellSpan > 1) repeat(cellSpan - 1) {
                                curRichRow.add(DocTableCell(text = "", bgColorArgb = cellBgArgb))
                            }
                            cellSpans.clear()
                        }
                        "tr" -> if (tblDepth == 1 && inRow) {
                            inRow = false
                            if (curRichRow.any { it.text.isNotEmpty() }) curRichRows.add(curRichRow.toList())
                        }
                        "tbl" -> {
                            if (tblDepth == 1) {
                                if (curRichRows.isNotEmpty()) {
                                    consecutiveBlanks = 0
                                    val maxCols = curRichRows.maxOfOrNull { it.size } ?: 1
                                    val normRich = curRichRows.map { r ->
                                        if (r.size < maxCols) r + List(maxCols - r.size) { DocTableCell("") } else r
                                    }
                                    val plainRows = normRich.map { r -> r.map { it.text } }
                                    out.add(
                                        DocBlock(
                                            text = "",
                                            tableRows = plainRows,
                                            richTableRows = normRich,
                                            spaceBeforeDp = 6f,
                                            spaceAfterDp = 10f
                                        )
                                    )
                                }
                                pendingTblImages.forEach { bmp ->
                                    consecutiveBlanks = 0
                                    out.add(DocBlock(text = "", image = bmp, spaceBeforeDp = 4f, spaceAfterDp = 8f))
                                }
                                pendingTblImages.clear()
                            }
                            tblDepth = (tblDepth - 1).coerceAtLeast(0)
                        }
                    }
                }
            }
            ev = xp.next()
        }

        if (decodedImgCount == 0) {
            zf.entries().toList()
                .filter { !it.isDirectory && it.name.startsWith("word/media/", true) }
                .sortedBy { it.name }
                .take(maxDocImages)
                .forEach { e ->
                    decodeImg(zf, e.name)?.let { bmp -> out.add(DocBlock(text = "", image = bmp)) }
                }
        }
        return out
    }

    // =========================================================================
    // 2. RICH ODT (OpenDocument Text) PARSER (Styles + Spans + Lists + Tables)
    // =========================================================================

    private fun parseOdtStyleXml(xml: String, target: MutableMap<String, DocParaStyle>) {
        runCatching {
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))
            var curName = ""
            var curSt: DocParaStyle? = null
            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val tag = xp.name.substringAfter(':')
                        when (tag) {
                            "style" -> {
                                curName = wordAttrVal(xp, "name").orEmpty()
                                curSt = if (curName.isNotEmpty()) DocParaStyle(basedOn = wordAttrVal(xp, "parent-style-name")) else null
                            }
                            "text-properties" -> curSt?.run?.let { r ->
                                wordAttrVal(xp, "font-weight")?.let { w -> r.bold = w.equals("bold", true) || (w.toIntOrNull() ?: 0) >= 600 }
                                wordAttrVal(xp, "font-style")?.let { s -> r.italic = s.equals("italic", true) || s.equals("oblique", true) }
                                wordAttrVal(xp, "text-underline-style")?.let { u -> r.underline = !u.equals("none", true) }
                                wordAttrVal(xp, "text-line-through-style")?.let { st -> r.strike = !st.equals("none", true) }
                                wordAttrVal(xp, "font-size")?.let { sz ->
                                    val pt = sz.removeSuffix("pt").removeSuffix("px").trim().toFloatOrNull()
                                    if (pt != null && pt in 6f..72f) r.fontSizeSp = (pt * 1.26f).coerceIn(10.5f, 38f)
                                }
                                (wordAttrVal(xp, "font-name") ?: wordAttrVal(xp, "font-family"))?.let { fn ->
                                    r.fontFamily = classifyFontFamily(fn)
                                }
                                wordAttrVal(xp, "color")?.let { c -> parseHexRgb(c)?.let { r.colorArgb = it } }
                                wordAttrVal(xp, "background-color")?.let { bg -> parseHexRgb(bg)?.let { r.highlightArgb = it } }
                                wordAttrVal(xp, "text-position")?.let { tp ->
                                    if (tp.startsWith("super", true)) r.vertAlign = 1
                                    else if (tp.startsWith("sub", true)) r.vertAlign = -1
                                }
                            }
                            "paragraph-properties" -> curSt?.let { p ->
                                wordAttrVal(xp, "text-align")?.let { parseAlignment(it)?.let { a -> p.alignment = a } }
                                wordAttrVal(xp, "margin-top")?.let { m -> parseOdfLenDp(m)?.let { p.spaceBeforeDp = it.coerceIn(0f, 36f) } }
                                wordAttrVal(xp, "margin-bottom")?.let { m -> parseOdfLenDp(m)?.let { p.spaceAfterDp = it.coerceIn(0f, 32f) } }
                                wordAttrVal(xp, "margin-left")?.let { m -> parseOdfLenDp(m)?.let { p.indentLeftDp = it.coerceIn(0f, 56f) } }
                                wordAttrVal(xp, "margin-right")?.let { m -> parseOdfLenDp(m)?.let { p.indentRightDp = it.coerceIn(0f, 48f) } }
                                wordAttrVal(xp, "text-indent")?.let { m -> parseOdfLenDp(m)?.let { if (it > 0f) p.firstLineIndentDp = it.coerceIn(0f, 36f) } }
                                wordAttrVal(xp, "line-height")?.let { lh ->
                                    if (lh.endsWith("%")) {
                                        lh.removeSuffix("%").toFloatOrNull()?.let { pct -> p.lineHeightMult = (pct / 100f * 1.24f).coerceIn(1.18f, 2.2f) }
                                    }
                                }
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> if (xp.name.substringAfter(':') == "style") {
                        curSt?.let { if (curName.isNotEmpty()) target[curName] = it }
                        curSt = null; curName = ""
                    }
                }
                ev = xp.next()
            }
        }
    }

    private fun parseOdfLenDp(raw: String): Float? {
        val s = raw.trim().lowercase(Locale.US)
        return when {
            s.endsWith("cm") -> s.removeSuffix("cm").toFloatOrNull()?.times(28.3f)
            s.endsWith("mm") -> s.removeSuffix("mm").toFloatOrNull()?.times(2.83f)
            s.endsWith("in") -> s.removeSuffix("in").toFloatOrNull()?.times(72f)
            s.endsWith("pt") -> s.removeSuffix("pt").toFloatOrNull()
            s.endsWith("px") -> s.removeSuffix("px").toFloatOrNull()?.times(0.75f)
            else -> null
        }
    }

    private fun parseOdtZip(zf: ZipFile, decodeImg: (ZipFile, String) -> Bitmap?): List<DocBlock> {
        val odtEntry = zf.getEntry("content.xml") ?: return emptyList()
        val rawStyles = HashMap<String, DocParaStyle>()
        zf.getEntry("styles.xml")?.let { se ->
            parseOdtStyleXml(zf.getInputStream(se).bufferedReader(Charsets.UTF_8).use { it.readText() }, rawStyles)
        }
        val contentXml = zf.getInputStream(odtEntry).bufferedReader(Charsets.UTF_8).use { it.readText() }
        parseOdtStyleXml(contentXml, rawStyles)

        fun resolveOdt(name: String, depth: Int = 0): DocParaStyle {
            val s = rawStyles[name] ?: return DocParaStyle()
            val p = if (!s.basedOn.isNullOrEmpty() && depth < 6) resolveOdt(s.basedOn.orEmpty(), depth + 1) else DocParaStyle()
            return DocParaStyle(
                alignment = s.alignment ?: p.alignment,
                spaceBeforeDp = s.spaceBeforeDp ?: p.spaceBeforeDp,
                spaceAfterDp = s.spaceAfterDp ?: p.spaceAfterDp,
                lineHeightMult = s.lineHeightMult ?: p.lineHeightMult,
                indentLeftDp = s.indentLeftDp ?: p.indentLeftDp,
                indentRightDp = s.indentRightDp ?: p.indentRightDp,
                firstLineIndentDp = s.firstLineIndentDp ?: p.firstLineIndentDp,
                run = p.run.overlayWith(s.run)
            )
        }

        val out = ArrayList<DocBlock>()
        val xp = xmlFactory.newPullParser()
        xp.setInput(StringReader(contentXml))
        var inBody = false
        var inBlock = false
        var heading = 0
        var listDepth = 0
        var inTable = false
        var inRow = false
        var inCell = false
        var imgCount = 0
        var curBlockStyle = DocParaStyle()
        val spanStack = ArrayList<DocRunStyle>()
        val curSpans = ArrayList<DocSpan>()
        val cellSpans = ArrayList<DocSpan>()
        val tblRows = ArrayList<List<DocTableCell>>()
        val tblRow = ArrayList<DocTableCell>()

        fun emitText(txt: String) {
            if (txt.isEmpty()) return
            var eff = curBlockStyle.run
            for (st in spanStack) eff = eff.overlayWith(st)
            val sp = DocSpan(
                text = txt,
                bold = eff.bold == true,
                italic = eff.italic == true,
                underline = eff.underline == true,
                strike = eff.strike == true,
                fontSizeSp = eff.fontSizeSp,
                colorArgb = eff.colorArgb,
                highlightArgb = eff.highlightArgb,
                fontFamily = eff.fontFamily ?: FONT_SANS,
                vertAlign = eff.vertAlign ?: 0
            )
            if (inCell) cellSpans.add(sp) else curSpans.add(sp)
        }

        var ev = xp.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    val tag = xp.name.substringAfter(':')
                    when (tag) {
                        "body" -> inBody = true
                        "list" -> if (inBody) listDepth++
                        "table" -> if (inBody) { inTable = true; tblRows.clear() }
                        "table-row" -> if (inTable) { inRow = true; tblRow.clear() }
                        "table-cell" -> if (inRow) { inCell = true; cellSpans.clear() }
                        "h", "p" -> if (inBody) {
                            inBlock = true; curSpans.clear(); spanStack.clear()
                            heading = if (tag == "h") (wordAttrVal(xp, "outline-level")?.toIntOrNull()?.coerceIn(1, 3) ?: 1) else 0
                            curBlockStyle = resolveOdt(wordAttrVal(xp, "style-name").orEmpty())
                        }
                        "span" -> if (inBlock) {
                            spanStack.add(resolveOdt(wordAttrVal(xp, "style-name").orEmpty()).run)
                        }
                        "s" -> if (inBlock) {
                            val c = wordAttrVal(xp, "c")?.toIntOrNull()?.coerceIn(1, 8) ?: 1
                            emitText(" ".repeat(c))
                        }
                        "tab" -> if (inBlock) emitText("    ")
                        "line-break" -> if (inBlock) emitText("\n")
                        "image" -> if (inBody && imgCount < 24) {
                            val href = wordAttrVal(xp, "href").orEmpty()
                            if (href.isNotEmpty()) {
                                decodeImg(zf, href.trimStart('/'))?.let { bmp ->
                                    imgCount++
                                    out.add(DocBlock(text = "", image = bmp, spaceBeforeDp = 4f, spaceAfterDp = 8f))
                                }
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> if (inBlock) emitText(xp.text.orEmpty())
                XmlPullParser.END_TAG -> {
                    val tag = xp.name.substringAfter(':')
                    when (tag) {
                        "body" -> inBody = false
                        "list" -> if (listDepth > 0) listDepth--
                        "span" -> if (spanStack.isNotEmpty()) spanStack.removeAt(spanStack.lastIndex)
                        "h", "p" -> if (inBlock) {
                            inBlock = false
                            if (!inCell) {
                                val (txt, sp) = trimBoundarySpans(curSpans)
                                if (txt.isNotEmpty()) {
                                    val isList = listDepth > 0 && heading == 0
                                    val marker = if (isList) when ((listDepth - 1) % 3) { 0 -> "•"; 1 -> "◦"; else -> "▪" } else null
                                    out.add(
                                        DocBlock(
                                            text = txt,
                                            spans = sp,
                                            headingLevel = heading,
                                            isBullet = isList,
                                            listMarker = marker,
                                            alignment = curBlockStyle.alignment ?: 0,
                                            indentLeftDp = maxOf(curBlockStyle.indentLeftDp ?: 0f, if (isList) ((listDepth - 1) * 16f).coerceAtMost(48f) else 0f),
                                            indentRightDp = curBlockStyle.indentRightDp ?: 0f,
                                            firstLineIndentDp = curBlockStyle.firstLineIndentDp ?: 0f,
                                            spaceBeforeDp = curBlockStyle.spaceBeforeDp ?: (if (heading > 0) 10f else 0f),
                                            spaceAfterDp = curBlockStyle.spaceAfterDp ?: (if (heading > 0) 5f else 6f),
                                            lineHeightMult = curBlockStyle.lineHeightMult ?: 1.44f
                                        )
                                    )
                                }
                            } else if (cellSpans.isNotEmpty()) {
                                cellSpans.add(DocSpan("\n"))
                            }
                        }
                        "table-cell" -> if (inCell) {
                            inCell = false
                            val (ct, cs) = trimBoundarySpans(cellSpans)
                            tblRow.add(DocTableCell(text = ct, spans = cs, alignment = curBlockStyle.alignment ?: 0))
                        }
                        "table-row" -> if (inRow) {
                            inRow = false
                            if (tblRow.any { it.text.isNotEmpty() }) tblRows.add(tblRow.toList())
                        }
                        "table" -> if (inTable) {
                            inTable = false
                            if (tblRows.isNotEmpty()) {
                                val maxC = tblRows.maxOfOrNull { it.size } ?: 1
                                val norm = tblRows.map { r -> if (r.size < maxC) r + List(maxC - r.size) { DocTableCell("") } else r }
                                out.add(
                                    DocBlock(
                                        text = "",
                                        tableRows = norm.map { r -> r.map { it.text } },
                                        richTableRows = norm,
                                        spaceBeforeDp = 6f,
                                        spaceAfterDp = 10f
                                    )
                                )
                            }
                        }
                    }
                }
            }
            ev = xp.next()
        }
        return out
    }

    // =========================================================================
    // 3. RICH RTF PARSER (Full Group Stack: Font Family, Size, Bold, Italic, Underline, Color, Align, Spacing)
    // =========================================================================

    private data class RtfState(
        var bold: Boolean = false,
        var italic: Boolean = false,
        var underline: Boolean = false,
        var strike: Boolean = false,
        var fontSizeSp: Float? = null,
        var fontIdx: Int = 0,
        var colorIdx: Int = 0,
        var highlightIdx: Int = 0,
        var vertAlign: Int = 0,
        var allCaps: Boolean = false,
        var ucSkip: Int = 1
    )

    fun parseRtfRich(raw: String): List<DocBlock> {
        // 1. Pre-parse `\fonttbl` and `\colortbl` for exact font family & color palette
        val fontFamilies = HashMap<Int, Int>()
        val colorTable = ArrayList<Int?>()
        colorTable.add(null) // index 0 = auto

        val fontTblIdx = raw.indexOf("\\fonttbl")
        if (fontTblIdx >= 0) {
            var p = fontTblIdx
            var depth = 0
            while (p < raw.length && raw[p] != '{') p--
            if (p >= 0) {
                val endScan = min(raw.length, p + 16_000)
                val sb = StringBuilder()
                while (p < endScan) {
                    val c = raw[p++]
                    if (c == '{') depth++ else if (c == '}') { depth--; if (depth <= 0) break }
                    sb.append(c)
                }
                for (m in RTF_FONT_ENTRY_RE.findAll(sb.toString())) {
                    val idx = m.groupValues[1].toIntOrNull() ?: continue
                    val body = m.groupValues[2]
                    val fam = when {
                        body.contains("\\fmodern") -> FONT_MONO
                        body.contains("\\fscript") -> FONT_CURSIVE
                        body.contains("\\froman") -> FONT_SERIF
                        body.contains("\\fswiss") -> FONT_SANS
                        else -> classifyFontFamily(body.replace(RTF_CTRL_RE, ""))
                    }
                    fontFamilies[idx] = fam
                }
            }
        }

        val colTblIdx = raw.indexOf("\\colortbl")
        if (colTblIdx >= 0) {
            val end = raw.indexOf('}', colTblIdx).takeIf { it > colTblIdx } ?: min(raw.length, colTblIdx + 4000)
            val entries = raw.substring(colTblIdx + 9, end).split(';')
            for (e in entries) {
                val r = RTF_RED_RE.find(e)?.groupValues?.get(1)?.toIntOrNull()
                val g = RTF_GREEN_RE.find(e)?.groupValues?.get(1)?.toIntOrNull()
                val b = RTF_BLUE_RE.find(e)?.groupValues?.get(1)?.toIntOrNull()
                if (r != null && g != null && b != null) {
                    colorTable.add((0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF))
                } else if (colorTable.size > 1) {
                    colorTable.add(null)
                }
            }
        }

        val out = ArrayList<DocBlock>()
        val stack = ArrayList<RtfState>()
        var st = RtfState()
        var align = 0
        var spaceBeforeDp = 0f
        var spaceAfterDp = 6f
        var lineHeightMult = 1.44f
        var indentLeftDp = 0f
        var indentRightDp = 0f
        var firstIndentDp = 0f

        val curSpans = ArrayList<DocSpan>()
        val runBuf = StringBuilder()

        fun flushRun() {
            if (runBuf.isEmpty()) return
            val txt = runBuf.toString()
            runBuf.setLength(0)
            curSpans.add(
                DocSpan(
                    text = txt,
                    bold = st.bold,
                    italic = st.italic,
                    underline = st.underline,
                    strike = st.strike,
                    fontSizeSp = st.fontSizeSp,
                    colorArgb = colorTable.getOrNull(st.colorIdx),
                    highlightArgb = colorTable.getOrNull(st.highlightIdx),
                    fontFamily = fontFamilies[st.fontIdx] ?: FONT_SANS,
                    vertAlign = st.vertAlign,
                    allCaps = st.allCaps
                )
            )
        }

        fun flushPara() {
            flushRun()
            val (txt, sp) = trimBoundarySpans(curSpans)
            curSpans.clear()
            if (txt.isNotEmpty()) {
                out.add(
                    DocBlock(
                        text = txt,
                        spans = sp,
                        alignment = align,
                        indentLeftDp = indentLeftDp,
                        indentRightDp = indentRightDp,
                        firstLineIndentDp = firstIndentDp,
                        spaceBeforeDp = spaceBeforeDp,
                        spaceAfterDp = spaceAfterDp,
                        lineHeightMult = lineHeightMult
                    )
                )
            }
        }

        var i = 0
        val n = raw.length
        var depth = 0
        var skipDepth = -1
        while (i < n) {
            val c = raw[i]
            when (c) {
                '{' -> {
                    flushRun()
                    stack.add(st.copy())
                    depth++
                    val ahead = raw.substring(i + 1, min(n, i + 20))
                    if (skipDepth < 0 && (ahead.startsWith("\\fonttbl") || ahead.startsWith("\\colortbl") ||
                            ahead.startsWith("\\stylesheet") || ahead.startsWith("\\info") ||
                            ahead.startsWith("\\*\\") || ahead.startsWith("\\pict") ||
                            ahead.startsWith("\\header") || ahead.startsWith("\\footer"))
                    ) {
                        skipDepth = depth
                    }
                    i++
                }
                '}' -> {
                    if (skipDepth < 0) flushRun()
                    if (skipDepth == depth) skipDepth = -1
                    depth = (depth - 1).coerceAtLeast(0)
                    if (stack.isNotEmpty()) st = stack.removeAt(stack.lastIndex)
                    i++
                }
                '\\' -> {
                    i++
                    if (i >= n) break
                    val nc = raw[i]
                    if (nc == '\'' && i + 2 < n) {
                        val hex = raw.substring(i + 1, i + 3).toIntOrNull(16)
                        if (skipDepth < 0 && hex != null) runBuf.append(hex.toChar())
                        i += 3
                    } else if (nc == '\\' || nc == '{' || nc == '}') {
                        if (skipDepth < 0) runBuf.append(nc)
                        i++
                    } else if (nc == '~') {
                        if (skipDepth < 0) runBuf.append('\u00A0')
                        i++
                    } else if (nc == '\n' || nc == '\r') {
                        if (skipDepth < 0) flushPara()
                        i++
                    } else if (nc.isLetter()) {
                        val start = i
                        while (i < n && raw[i].isLetter()) i++
                        val word = raw.substring(start, i)
                        val numStart = i
                        if (i < n && (raw[i] == '-' || raw[i].isDigit())) {
                            i++
                            while (i < n && raw[i].isDigit()) i++
                        }
                        val num = raw.substring(numStart, i).toIntOrNull()
                        if (i < n && raw[i] == ' ') i++
                        if (skipDepth < 0) {
                            when (word) {
                                "par" -> flushPara()
                                "line" -> runBuf.append('\n')
                                "tab" -> runBuf.append("    ")
                                "page" -> {
                                    flushPara()
                                    if (out.isNotEmpty()) out.add(DocBlock("", isPageBreak = true, spaceBeforeDp = 6f, spaceAfterDp = 6f))
                                }
                                "pard" -> {
                                    flushRun()
                                    align = 0; spaceBeforeDp = 0f; spaceAfterDp = 6f; lineHeightMult = 1.44f
                                    indentLeftDp = 0f; indentRightDp = 0f; firstIndentDp = 0f
                                }
                                "plain" -> {
                                    flushRun()
                                    st = RtfState(ucSkip = st.ucSkip)
                                }
                                "b" -> { flushRun(); st.bold = num != 0 }
                                "i" -> { flushRun(); st.italic = num != 0 }
                                "ul", "uldb", "ulth" -> { flushRun(); st.underline = num != 0 }
                                "ulnone" -> { flushRun(); st.underline = false }
                                "strike", "striked" -> { flushRun(); st.strike = num != 0 }
                                "caps", "scaps" -> { flushRun(); st.allCaps = num != 0 }
                                "super" -> { flushRun(); st.vertAlign = 1 }
                                "sub" -> { flushRun(); st.vertAlign = -1 }
                                "nosupersub" -> { flushRun(); st.vertAlign = 0 }
                                "fs" -> if (num != null && num in 10..144) {
                                    flushRun(); st.fontSizeSp = (num * 0.5f * 1.28f).coerceIn(10.5f, 38f)
                                }
                                "f" -> if (num != null) { flushRun(); st.fontIdx = num }
                                "cf" -> if (num != null) { flushRun(); st.colorIdx = num }
                                "highlight", "cb" -> if (num != null) { flushRun(); st.highlightIdx = num }
                                "ql" -> align = 0
                                "qc" -> align = 1
                                "qr" -> align = 2
                                "qj" -> align = 3
                                "sb" -> if (num != null && num >= 0) spaceBeforeDp = (num / 20f).coerceIn(0f, 36f)
                                "sa" -> if (num != null && num >= 0) spaceAfterDp = (num / 20f).coerceIn(0f, 32f)
                                "sl" -> if (num != null && num > 0) lineHeightMult = (num / 240f * 1.24f).coerceIn(1.18f, 2.2f)
                                "li" -> if (num != null && num >= 0) indentLeftDp = (num / 20f * 0.65f).coerceIn(0f, 64f)
                                "ri" -> if (num != null && num >= 0) indentRightDp = (num / 20f * 0.65f).coerceIn(0f, 52f)
                                "fi" -> if (num != null && num > 0) firstIndentDp = (num / 20f * 0.65f).coerceIn(0f, 40f)
                                "uc" -> if (num != null && num in 0..4) st.ucSkip = num
                                "u" -> if (num != null) {
                                    runBuf.append((if (num < 0) num + 65536 else num).toChar())
                                    // Skip the `\ucN` ASCII fallback replacement characters after `\uN`
                                    var skipped = 0
                                    while (skipped < st.ucSkip && i < n && raw[i] != '}' && raw[i] != '{') {
                                        if (raw[i] == '\\' && i + 3 < n && raw[i + 1] == '\'') i += 4 else i++
                                        skipped++
                                    }
                                }
                                "emdash" -> runBuf.append('—')
                                "endash" -> runBuf.append('–')
                                "lquote" -> runBuf.append('‘')
                                "rquote" -> runBuf.append('’')
                                "ldblquote" -> runBuf.append('“')
                                "rdblquote" -> runBuf.append('”')
                                "bullet" -> runBuf.append('•')
                            }
                        }
                    } else {
                        i++
                    }
                }
                '\r', '\n' -> i++
                else -> {
                    if (skipDepth < 0) runBuf.append(c)
                    i++
                }
            }
        }
        flushPara()
        return out
    }

    // =========================================================================
    // 4. RICH PPTX & ODP PRESENTATION PARSER (Theme + Per-Run Styles + Rich Tables)
    // =========================================================================

    private data class SlideParsedPara(
        val text: String,
        val spans: List<DocSpan>,
        val level: Int,
        val alignment: Int,
        val bulletChar: String?, // null = default bullet, "" = explicitly no bullet, non-empty = explicit marker
        val maxSzHundredths: Int,
        val spaceBeforeDp: Float,
        val spaceAfterDp: Float,
        val lineHeightMult: Float
    )

    fun parsePptxZip(
        zf: ZipFile,
        parseRels: (ZipFile, String) -> Map<String, String>,
        resolveTarget: (String, String) -> String,
        decodeImg: (ZipFile, String) -> Bitmap?
    ): List<SlideData> {
        val out = ArrayList<SlideData>()
        // OpenDocument Presentation (.odp)
        val odpEntry = zf.getEntry("content.xml")
        if (odpEntry != null && zf.getEntry("ppt/presentation.xml") == null) {
            val xml = zf.getInputStream(odpEntry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))
            var inPage = false; var inP = false; var slideNum = 0
            val pBuf = StringBuilder(); val paras = ArrayList<String>(); val imgs = ArrayList<Bitmap>()
            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (xp.name.substringAfter(':')) {
                        "page" -> { inPage = true; slideNum++; paras.clear(); imgs.clear() }
                        "p" -> if (inPage) { inP = true; pBuf.setLength(0) }
                        "image" -> if (inPage && imgs.size < 4) {
                            val href = wordAttrVal(xp, "href").orEmpty()
                            if (href.isNotEmpty()) decodeImg(zf, href.trimStart('/'))?.let { imgs.add(it) }
                        }
                    }
                    XmlPullParser.TEXT -> if (inP) pBuf.append(xp.text.orEmpty())
                    XmlPullParser.END_TAG -> when (xp.name.substringAfter(':')) {
                        "p" -> if (inP) {
                            inP = false
                            val t = pBuf.toString().trim()
                            if (t.isNotEmpty()) paras.add(t)
                        }
                        "page" -> if (inPage) {
                            inPage = false
                            val title = paras.firstOrNull().orEmpty().ifBlank { "Slide $slideNum" }
                            val body = if (paras.size > 1) paras.drop(1) else emptyList()
                            out.add(
                                SlideData(
                                    number = slideNum,
                                    title = title,
                                    bullets = body.map { SlideBullet(it, level = 0) },
                                    lines = body,
                                    images = imgs.toList(),
                                    isCoverSlide = slideNum == 1 && body.size <= 2
                                )
                            )
                        }
                    }
                }
                ev = xp.next()
            }
            return out
        }

        val theme = parseOfficeTheme(zf, "ppt/theme/theme1.xml")
        // Master slide fallback background color
        var masterBgArgb: Int? = null
        zf.getEntry("ppt/slideMasters/slideMaster1.xml")?.let { me ->
            runCatching {
                val xml = zf.getInputStream(me).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val xp = xmlFactory.newPullParser()
                xp.setInput(StringReader(xml))
                var inBg = false
                var ev = xp.eventType
                while (ev != XmlPullParser.END_DOCUMENT && masterBgArgb == null) {
                    if (ev == XmlPullParser.START_TAG) {
                        when (xp.name.substringAfter(':')) {
                            "bg" -> inBg = true
                            "srgbClr" -> if (inBg) masterBgArgb = parseHexRgb(xp.getAttributeValue(null, "val"))
                            "schemeClr" -> if (inBg) masterBgArgb = theme.schemeColors[xp.getAttributeValue(null, "val")?.lowercase(Locale.US)]
                        }
                    } else if (ev == XmlPullParser.END_TAG && xp.name.substringAfter(':') == "bg") {
                        inBg = false
                    }
                    ev = xp.next()
                }
            }
        }

        // Exact slide order from ppt/presentation.xml + _rels
        val presRels = parseRels(zf, "ppt/_rels/presentation.xml.rels")
        val orderedPaths = ArrayList<String>()
        zf.getEntry("ppt/presentation.xml")?.let { pe ->
            runCatching {
                val xml = zf.getInputStream(pe).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val xp = xmlFactory.newPullParser()
                xp.setInput(StringReader(xml))
                var ev = xp.eventType
                while (ev != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG && xp.name.substringAfter(':') == "sldId") {
                        val rid = (0 until xp.attributeCount)
                            .firstOrNull { xp.getAttributeName(it).substringAfter(':') == "id" && xp.getAttributeName(it).contains(':') }
                            ?.let { xp.getAttributeValue(it) }.orEmpty()
                        val target = presRels[rid]
                        if (target != null) orderedPaths.add(resolveTarget("ppt", target))
                    }
                    ev = xp.next()
                }
            }
        }
        val slidePaths = if (orderedPaths.isNotEmpty()) {
            orderedPaths.filter { zf.getEntry(it) != null }
        } else {
            zf.entries().toList()
                .filter { !it.isDirectory && SLIDE_XML_RE.matches(it.name) }
                .sortedBy { DIGITS_RE.find(it.name)?.groupValues?.get(1)?.toIntOrNull() ?: 999 }
                .map { it.name }
        }

        fun extractPlainParas(xml: String): List<String> {
            val res = ArrayList<String>()
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))
            var inP = false; var inT = false
            val buf = StringBuilder()
            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (xp.name.substringAfter(':')) {
                        "p" -> { inP = true; buf.setLength(0) }
                        "t" -> if (inP) inT = true
                    }
                    XmlPullParser.TEXT -> if (inT) buf.append(xp.text.orEmpty())
                    XmlPullParser.END_TAG -> when (xp.name.substringAfter(':')) {
                        "t" -> inT = false
                        "p" -> {
                            inP = false
                            val line = buf.toString().trim()
                            if (line.isNotEmpty()) res.add(line)
                        }
                    }
                }
                ev = xp.next()
            }
            return res
        }

        var totalImgs = 0
        val maxDeckImgs = if (PerfTier.low) 28 else 64

        slidePaths.forEachIndexed { idx, slidePath ->
            val slideNum = idx + 1
            val entry = zf.getEntry(slidePath) ?: return@forEachIndexed
            val slideDir = slidePath.substringBeforeLast('/', "ppt/slides")
            val slideFile = slidePath.substringAfterLast('/')
            val rels = parseRels(zf, "$slideDir/_rels/$slideFile.rels")

            var bgArgb: Int? = null
            var titleText = ""
            var titleSpans: List<DocSpan> = emptyList()
            var titleAlign = 0
            var subtitleText = ""
            var subtitleSpans: List<DocSpan> = emptyList()
            var subtitleAlign = 0
            val bullets = ArrayList<SlideBullet>()
            val richTables = ArrayList<List<List<DocTableCell>>>()
            val images = ArrayList<Bitmap>()
            val seenSlideImgs = HashSet<String>()

            val xml = zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))

            var inBg = false
            var inSp = false
            var phType = ""
            var inTbl = false
            var inRow = false
            var inCell = false
            var inTcPr = false
            var cellBgArgb: Int? = null
            var cellAlign = 0
            var cellAlignSet = false
            var inP = false
            var inPpr = false
            var inSpcBef = false
            var inSpcAft = false
            var inLnSpc = false
            var inR = false
            var inRpr = false
            var inSolidFill = false
            var inHighlight = false
            var inT = false

            var pLevel = 0
            var pAlign = 0
            var pBulletChar: String? = null
            var pAutoNum = false
            var pAutoCounter = 0
            var pSpcBefDp = 0f
            var pSpcAftDp = 4f
            var pLnMult = 1.38f
            var maxRunSz = 0

            var rBold = false; var rItalic = false; var rUnder = false; var rStrike = false
            var rSzSp: Float? = null; var rColorArgb: Int? = null; var rHlArgb: Int? = null
            var rFontFam: Int? = null; var rVert = 0; var rCaps = false
            val rBuf = StringBuilder()

            val curParaSpans = ArrayList<DocSpan>()
            val cellSpans = ArrayList<DocSpan>()
            val shapeParas = ArrayList<SlideParsedPara>()
            val curRichRows = ArrayList<List<DocTableCell>>()
            val curRichRow = ArrayList<DocTableCell>()

            fun resetRunStyle() {
                rBold = false; rItalic = false; rUnder = false; rStrike = false
                rSzSp = null; rColorArgb = null; rHlArgb = null; rFontFam = null
                rVert = 0; rCaps = false; rBuf.setLength(0)
            }

            fun flushRun() {
                val t = rBuf.toString()
                rBuf.setLength(0)
                if (t.isEmpty()) return
                val defFam = if (phType == "title" || phType == "ctrtitle") theme.majorFontFamily else theme.minorFontFamily
                val sp = DocSpan(
                    text = t,
                    bold = rBold,
                    italic = rItalic,
                    underline = rUnder,
                    strike = rStrike,
                    fontSizeSp = rSzSp,
                    colorArgb = rColorArgb,
                    highlightArgb = rHlArgb,
                    fontFamily = rFontFam ?: defFam,
                    vertAlign = rVert,
                    allCaps = rCaps
                )
                curParaSpans.add(sp)
            }

            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val tag = xp.name.substringAfter(':')
                        when (tag) {
                            "bg" -> inBg = true
                            "srgbClr" -> {
                                val rgb = parseHexRgb(xp.getAttributeValue(null, "val"))
                                when {
                                    inBg && bgArgb == null -> bgArgb = rgb
                                    inTcPr && inSolidFill && cellBgArgb == null -> cellBgArgb = rgb
                                    inRpr && inHighlight -> rHlArgb = rgb
                                    inRpr && inSolidFill -> rColorArgb = rgb
                                }
                            }
                            "schemeClr" -> {
                                val rgb = theme.schemeColors[xp.getAttributeValue(null, "val")?.lowercase(Locale.US)]
                                when {
                                    inBg && bgArgb == null -> bgArgb = rgb
                                    inTcPr && inSolidFill && cellBgArgb == null -> cellBgArgb = rgb
                                    inRpr && inHighlight -> rHlArgb = rgb
                                    inRpr && inSolidFill -> rColorArgb = rgb
                                }
                            }
                            "sp" -> { inSp = true; phType = ""; shapeParas.clear(); pAutoCounter = 0 }
                            "ph" -> if (inSp) {
                                phType = xp.getAttributeValue(null, "type").orEmpty().lowercase(Locale.US)
                            }
                            "tbl" -> { inTbl = true; curRichRows.clear() }
                            "tr" -> if (inTbl) { inRow = true; curRichRow.clear() }
                            "tc" -> if (inRow) {
                                inCell = true; inTcPr = false; cellBgArgb = null
                                cellAlign = 0; cellAlignSet = false; cellSpans.clear()
                            }
                            "tcPr" -> if (inCell) inTcPr = true
                            "p" -> if (inSp || inCell) {
                                inP = true; inPpr = false; curParaSpans.clear()
                                pLevel = 0; pAlign = 0; pBulletChar = null; pAutoNum = false
                                pSpcBefDp = 0f; pSpcAftDp = 4f; pLnMult = 1.38f; maxRunSz = 0
                            }
                            "pPr" -> if (inP) {
                                inPpr = true
                                pLevel = xp.getAttributeValue(null, "lvl")?.toIntOrNull()?.coerceIn(0, 4) ?: 0
                                parseAlignment(xp.getAttributeValue(null, "algn"))?.let { pAlign = it }
                            }
                            "buNone" -> if (inPpr) pBulletChar = ""
                            "buChar" -> if (inPpr) pBulletChar = xp.getAttributeValue(null, "char") ?: "•"
                            "buAutoNum" -> if (inPpr) pAutoNum = true
                            "spcBef" -> if (inPpr) inSpcBef = true
                            "spcAft" -> if (inPpr) inSpcAft = true
                            "lnSpc" -> if (inPpr) inLnSpc = true
                            "spcPts" -> {
                                val pts = (xp.getAttributeValue(null, "val")?.toFloatOrNull() ?: 0f) / 100f
                                if (inSpcBef) pSpcBefDp = pts.coerceIn(0f, 24f)
                                else if (inSpcAft) pSpcAftDp = pts.coerceIn(0f, 24f)
                            }
                            "spcPct" -> if (inLnSpc) {
                                val pct = (xp.getAttributeValue(null, "val")?.toFloatOrNull() ?: 100000f) / 100000f
                                pLnMult = (pct * 1.24f).coerceIn(1.15f, 2.0f)
                            }
                            "r" -> if (inP) { inR = true; inRpr = false; resetRunStyle() }
                            "rPr" -> if (inR) {
                                inRpr = true
                                val bAttr = xp.getAttributeValue(null, "b")
                                if (bAttr != null) rBold = bAttr == "1" || bAttr.equals("true", true)
                                val iAttr = xp.getAttributeValue(null, "i")
                                if (iAttr != null) rItalic = iAttr == "1" || iAttr.equals("true", true)
                                val uAttr = xp.getAttributeValue(null, "u")
                                if (uAttr != null) rUnder = !uAttr.equals("none", true)
                                val sAttr = xp.getAttributeValue(null, "strike")
                                if (sAttr != null) rStrike = !sAttr.equals("noStrike", true) && !sAttr.equals("none", true)
                                val capAttr = xp.getAttributeValue(null, "cap")
                                if (capAttr != null) rCaps = capAttr.equals("all", true) || capAttr.equals("small", true)
                                val baseAttr = xp.getAttributeValue(null, "baseline")?.toIntOrNull()
                                if (baseAttr != null) rVert = if (baseAttr > 0) 1 else if (baseAttr < 0) -1 else 0
                                val sz = xp.getAttributeValue(null, "sz")?.toIntOrNull()
                                if (sz != null && sz in 800..9600) {
                                    if (sz > maxRunSz) maxRunSz = sz
                                    // Map PowerPoint slide pts (18pt body -> 14.5sp, 32pt title -> 22.5sp) proportionally!
                                    rSzSp = (sz / 100f * 0.76f).coerceIn(11f, 32f)
                                }
                            }
                            "solidFill" -> if (inRpr || inTcPr) inSolidFill = true
                            "highlight" -> if (inRpr) inHighlight = true
                            "latin" -> if (inRpr) {
                                val tf = xp.getAttributeValue(null, "typeface").orEmpty()
                                when {
                                    tf.startsWith("+mj", true) -> rFontFam = theme.majorFontFamily
                                    tf.startsWith("+mn", true) -> rFontFam = theme.minorFontFamily
                                    tf.isNotEmpty() -> rFontFam = classifyFontFamily(tf)
                                }
                            }
                            "t" -> if (inR) inT = true
                            "br" -> if (inR) rBuf.append("\n")
                            "blip" -> if (totalImgs < maxDeckImgs && images.size < 4) {
                                val rid = (0 until xp.attributeCount)
                                    .firstOrNull { xp.getAttributeName(it).substringAfter(':') == "embed" }
                                    ?.let { xp.getAttributeValue(it) }.orEmpty()
                                val tgt = rels[rid]
                                if (tgt != null && !tgt.startsWith("http", true)) {
                                    val imgPath = resolveTarget(slideDir, tgt)
                                    if (seenSlideImgs.add(imgPath.lowercase(Locale.US))) {
                                        decodeImg(zf, imgPath)?.let { bmp ->
                                            images.add(bmp)
                                            totalImgs++
                                        }
                                    }
                                }
                            }
                        }
                    }
                    XmlPullParser.TEXT -> if (inT && inR) rBuf.append(xp.text.orEmpty())
                    XmlPullParser.END_TAG -> {
                        val tag = xp.name.substringAfter(':')
                        when (tag) {
                            "bg" -> inBg = false
                            "t" -> inT = false
                            "solidFill" -> inSolidFill = false
                            "highlight" -> inHighlight = false
                            "rPr" -> { inRpr = false; inSolidFill = false; inHighlight = false }
                            "r" -> if (inR) { flushRun(); inR = false }
                            "spcBef" -> inSpcBef = false
                            "spcAft" -> inSpcAft = false
                            "lnSpc" -> inLnSpc = false
                            "pPr" -> { inPpr = false; inSpcBef = false; inSpcAft = false; inLnSpc = false }
                            "tcPr" -> { inTcPr = false; inSolidFill = false }
                            "p" -> if (inP) {
                                if (inR) { flushRun(); inR = false }
                                inP = false
                                val (pTxt, pSpans) = trimBoundarySpans(curParaSpans)
                                curParaSpans.clear()
                                if (inCell) {
                                    if (pTxt.isNotEmpty()) {
                                        if (!cellAlignSet) { cellAlign = pAlign; cellAlignSet = true }
                                        if (cellSpans.isNotEmpty()) cellSpans.add(DocSpan("\n"))
                                        cellSpans.addAll(pSpans)
                                    }
                                } else if (pTxt.isNotEmpty()) {
                                    val bChar = if (pAutoNum) {
                                        pAutoCounter++
                                        "$pAutoCounter."
                                    } else pBulletChar
                                    shapeParas.add(
                                        SlideParsedPara(
                                            text = pTxt,
                                            spans = pSpans,
                                            level = pLevel,
                                            alignment = pAlign,
                                            bulletChar = bChar,
                                            maxSzHundredths = maxRunSz,
                                            spaceBeforeDp = pSpcBefDp,
                                            spaceAfterDp = pSpcAftDp,
                                            lineHeightMult = pLnMult
                                        )
                                    )
                                }
                            }
                            "sp" -> if (inSp) {
                                inSp = false
                                val isNoisePh = phType == "sldnum" || phType == "ftr" || phType == "dt"
                                if (!isNoisePh && shapeParas.isNotEmpty()) {
                                    when (phType) {
                                        "title", "ctrtitle" -> {
                                            if (titleText.isEmpty()) {
                                                titleText = shapeParas.joinToString(" ") { it.text }
                                                val merged = ArrayList<DocSpan>()
                                                shapeParas.forEachIndexed { pi, sp ->
                                                    if (pi > 0) merged.add(DocSpan(" "))
                                                    merged.addAll(sp.spans)
                                                }
                                                titleSpans = mergeAdjacentSpans(merged)
                                                titleAlign = shapeParas.first().alignment
                                            } else {
                                                shapeParas.forEach { p ->
                                                    bullets.add(SlideBullet(p.text, p.spans, p.level, p.alignment, p.bulletChar, p.spaceBeforeDp, p.spaceAfterDp, p.lineHeightMult))
                                                }
                                            }
                                        }
                                        "subtitle" -> {
                                            if (subtitleText.isEmpty()) {
                                                subtitleText = shapeParas.joinToString("\n") { it.text }
                                                val merged = ArrayList<DocSpan>()
                                                shapeParas.forEachIndexed { pi, sp ->
                                                    if (pi > 0) merged.add(DocSpan("\n"))
                                                    merged.addAll(sp.spans)
                                                }
                                                subtitleSpans = mergeAdjacentSpans(merged)
                                                subtitleAlign = shapeParas.first().alignment
                                            } else {
                                                shapeParas.forEach { p ->
                                                    bullets.add(SlideBullet(p.text, p.spans, p.level, p.alignment, p.bulletChar, p.spaceBeforeDp, p.spaceAfterDp, p.lineHeightMult))
                                                }
                                            }
                                        }
                                        else -> {
                                            val first = shapeParas.first()
                                            if (titleText.isEmpty() && first.maxSzHundredths >= 2600 && first.text.length <= 120) {
                                                titleText = first.text
                                                titleSpans = first.spans
                                                titleAlign = first.alignment
                                                shapeParas.drop(1).forEach { p ->
                                                    bullets.add(SlideBullet(p.text, p.spans, p.level, p.alignment, p.bulletChar, p.spaceBeforeDp, p.spaceAfterDp, p.lineHeightMult))
                                                }
                                            } else {
                                                shapeParas.forEach { p ->
                                                    if (!(p.text == slideNum.toString() && shapeParas.size == 1)) {
                                                        bullets.add(SlideBullet(p.text, p.spans, p.level, p.alignment, p.bulletChar, p.spaceBeforeDp, p.spaceAfterDp, p.lineHeightMult))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                shapeParas.clear()
                            }
                            "tc" -> if (inCell) {
                                inCell = false
                                val (ct, cs) = trimBoundarySpans(cellSpans)
                                curRichRow.add(DocTableCell(ct, cs, cellAlign, cellBgArgb))
                                cellSpans.clear()
                            }
                            "tr" -> if (inRow) {
                                inRow = false
                                if (curRichRow.any { it.text.isNotEmpty() }) curRichRows.add(curRichRow.toList())
                            }
                            "tbl" -> if (inTbl) {
                                inTbl = false
                                if (curRichRows.isNotEmpty()) {
                                    val maxC = curRichRows.maxOfOrNull { it.size } ?: 1
                                    richTables.add(curRichRows.map { r -> if (r.size < maxC) r + List(maxC - r.size) { DocTableCell("") } else r })
                                }
                            }
                        }
                    }
                }
                ev = xp.next()
            }

            val notesTarget = rels.values.firstOrNull { it.contains("notesSlide", ignoreCase = true) }
            val notesPath = if (notesTarget != null) resolveTarget(slideDir, notesTarget) else "ppt/notesSlides/notesSlide$slideNum.xml"
            val notes = zf.getEntry(notesPath)?.let { ne ->
                val nXml = zf.getInputStream(ne).bufferedReader(Charsets.UTF_8).use { it.readText() }
                extractPlainParas(nXml).filterNot { it == slideNum.toString() }.joinToString("\n")
            }.orEmpty()

            if (titleText.isEmpty() && bullets.isNotEmpty() && images.isEmpty()) {
                val firstB = bullets.removeAt(0)
                titleText = firstB.text
                titleSpans = firstB.spans
                titleAlign = firstB.alignment
            }
            val finalTitle = titleText.ifBlank { if (images.isNotEmpty() && bullets.isEmpty() && richTables.isEmpty()) "" else "Slide $slideNum" }
            val plainLines = buildList {
                if (subtitleText.isNotBlank()) add(subtitleText)
                bullets.forEach { add(it.text) }
            }
            val plainTables = richTables.map { t -> t.map { r -> r.map { it.text } } }
            val isCover = slideNum == 1 && (subtitleText.isNotBlank() || (bullets.size <= 2 && richTables.isEmpty()))
            out.add(
                SlideData(
                    number = slideNum,
                    title = finalTitle,
                    titleSpans = titleSpans,
                    titleAlign = titleAlign,
                    subtitle = subtitleText,
                    subtitleSpans = subtitleSpans,
                    subtitleAlign = subtitleAlign,
                    bullets = bullets,
                    lines = plainLines,
                    images = images,
                    tables = plainTables,
                    richTables = richTables,
                    bgColorArgb = bgArgb ?: masterBgArgb,
                    notes = notes,
                    isCoverSlide = isCover
                )
            )
        }
        return out
    }

    // =========================================================================
    // 5. RICH XLSX & ODS SPREADSHEET PARSER (Fonts + Fills + Alignments + Col Widths)
    // =========================================================================

    private fun colIndexFromCellRef(ref: String): Int {
        var col = 0
        for (ch in ref) {
            if (!ch.isLetter()) break
            col = col * 26 + (ch.uppercaseChar() - 'A' + 1)
        }
        return (col - 1).coerceAtLeast(0)
    }

    private fun parseXlsxCellStyles(zf: ZipFile): List<SheetCellStyle> {
        val entry = zf.getEntry("xl/styles.xml") ?: return emptyList()
        val fonts = ArrayList<SheetCellStyle>()
        val fills = ArrayList<Int?>()
        val xfs = ArrayList<SheetCellStyle>()
        runCatching {
            val xml = zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))
            var section = ""
            var inFont = false; var curFont = SheetCellStyle()
            var inFill = false; var curFillBg: Int? = null; var curFillPattern = ""
            var inXf = false; var curXf = SheetCellStyle()
            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val tag = xp.name.substringAfter(':')
                        when (tag) {
                            "fonts" -> section = "fonts"
                            "fills" -> section = "fills"
                            "cellXfs" -> section = "cellXfs"
                            "cellStyleXfs" -> section = "cellStyleXfs"
                            "font" -> if (section == "fonts") { inFont = true; curFont = SheetCellStyle() }
                            "b" -> if (inFont) curFont = curFont.copy(bold = parseWordBoolAttr(xp))
                            "i" -> if (inFont) curFont = curFont.copy(italic = parseWordBoolAttr(xp))
                            "u" -> if (inFont) {
                                val v = xp.getAttributeValue(null, "val")?.lowercase(Locale.US)
                                curFont = curFont.copy(underline = v == null || v != "none")
                            }
                            "strike" -> if (inFont) curFont = curFont.copy(strike = parseWordBoolAttr(xp))
                            "sz" -> if (inFont) {
                                val pt = xp.getAttributeValue(null, "val")?.toFloatOrNull()
                                if (pt != null && pt in 7f..36f) {
                                    curFont = curFont.copy(fontSizeSp = (pt * 1.16f).coerceIn(10.5f, 24f))
                                }
                            }
                            "name" -> if (inFont) {
                                xp.getAttributeValue(null, "val")?.let { fn ->
                                    curFont = curFont.copy(fontFamily = classifyFontFamily(fn))
                                }
                            }
                            "color" -> if (inFont) {
                                parseHexRgb(xp.getAttributeValue(null, "rgb"))?.let { argb ->
                                    curFont = curFont.copy(textColorArgb = argb)
                                }
                            }
                            "fill" -> if (section == "fills") { inFill = true; curFillBg = null; curFillPattern = "" }
                            "patternFill" -> if (inFill) {
                                curFillPattern = xp.getAttributeValue(null, "patternType").orEmpty().lowercase(Locale.US)
                            }
                            "fgColor" -> if (inFill && curFillPattern == "solid") {
                                parseHexRgb(xp.getAttributeValue(null, "rgb"))?.let { curFillBg = it }
                            }
                            "xf" -> if (section == "cellXfs") {
                                inXf = true
                                val fId = xp.getAttributeValue(null, "fontId")?.toIntOrNull() ?: 0
                                val bgId = xp.getAttributeValue(null, "fillId")?.toIntOrNull() ?: 0
                                val f = fonts.getOrNull(fId) ?: SheetCellStyle()
                                val bg = fills.getOrNull(bgId)
                                curXf = f.copy(bgColorArgb = bg)
                            }
                            "alignment" -> if (inXf) {
                                val h = xp.getAttributeValue(null, "horizontal")?.lowercase(Locale.US)
                                val al = when (h) {
                                    "left" -> 0
                                    "center", "centercontinuous" -> 1
                                    "right" -> 2
                                    else -> -1
                                }
                                curXf = curXf.copy(alignment = al)
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> when (xp.name.substringAfter(':')) {
                        "fonts", "fills", "cellXfs", "cellStyleXfs" -> section = ""
                        "font" -> if (inFont) { inFont = false; fonts.add(curFont) }
                        "fill" -> if (inFill) { inFill = false; fills.add(curFillBg) }
                        "xf" -> if (inXf) { inXf = false; xfs.add(curXf) }
                    }
                }
                ev = xp.next()
            }
        }
        return xfs
    }

    fun parseXlsxZip(zf: ZipFile): List<SheetData> {
        // OpenDocument Spreadsheet (.ods -> content.xml)
        val odsEntry = zf.getEntry("content.xml")
        if (odsEntry != null && zf.getEntry("xl/workbook.xml") == null) {
            val out = ArrayList<SheetData>()
            val xml = zf.getInputStream(odsEntry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))
            var sheetName = "Sheet 1"
            val rows = ArrayList<List<String>>()
            var curRow = ArrayList<String>()
            var inP = false
            val pBuf = StringBuilder()
            var colRepeat = 1
            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (xp.name.substringAfter(':')) {
                        "table" -> {
                            sheetName = wordAttrVal(xp, "name").orEmpty().ifBlank { "Sheet ${out.size + 1}" }
                            rows.clear()
                        }
                        "table-row" -> curRow = ArrayList()
                        "table-cell" -> {
                            colRepeat = wordAttrVal(xp, "number-columns-repeated")?.toIntOrNull()?.coerceIn(1, 32) ?: 1
                            pBuf.setLength(0)
                        }
                        "p" -> inP = true
                    }
                    XmlPullParser.TEXT -> if (inP) pBuf.append(xp.text.orEmpty())
                    XmlPullParser.END_TAG -> when (xp.name.substringAfter(':')) {
                        "p" -> inP = false
                        "table-cell" -> {
                            val txt = pBuf.toString().trim()
                            if (txt.isNotEmpty() || curRow.size < 36) {
                                val rep = if (txt.isEmpty()) min(colRepeat, 8) else min(colRepeat, 20)
                                repeat(rep) { if (curRow.size < 40) curRow.add(txt) }
                            }
                        }
                        "table-row" -> if (curRow.any { it.isNotEmpty() } && rows.size < 2000) {
                            while (curRow.isNotEmpty() && curRow.last().isEmpty()) curRow.removeAt(curRow.lastIndex)
                            rows.add(curRow.toList())
                        }
                        "table" -> if (rows.isNotEmpty()) {
                            val maxC = rows.maxOfOrNull { it.size } ?: 1
                            val norm = rows.map { r -> if (r.size < maxC) r + List(maxC - r.size) { "" } else r }
                            out.add(SheetData(sheetName, norm))
                        }
                    }
                }
                ev = xp.next()
            }
            return out
        }

        val sheets = ArrayList<SheetData>()
        val cellStyleTable = parseXlsxCellStyles(zf)

        // 1. Shared strings
        val shared = ArrayList<String>()
        zf.getEntry("xl/sharedStrings.xml")?.let { ssEntry ->
            val xml = zf.getInputStream(ssEntry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))
            var inSi = false; var inT = false
            val buf = StringBuilder()
            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (xp.name.substringAfter(':')) {
                        "si" -> { inSi = true; buf.setLength(0) }
                        "t" -> if (inSi) inT = true
                    }
                    XmlPullParser.TEXT -> if (inT) buf.append(xp.text.orEmpty())
                    XmlPullParser.END_TAG -> when (xp.name.substringAfter(':')) {
                        "t" -> inT = false
                        "si" -> { inSi = false; shared.add(buf.toString()) }
                    }
                }
                ev = xp.next()
            }
        }

        // 2. Sheet names
        val sheetNames = ArrayList<String>()
        zf.getEntry("xl/workbook.xml")?.let { wbEntry ->
            val xml = zf.getInputStream(wbEntry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))
            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && xp.name.substringAfter(':') == "sheet") {
                    val nm = xp.getAttributeValue(null, "name").orEmpty()
                    if (nm.isNotEmpty()) sheetNames.add(nm)
                }
                ev = xp.next()
            }
        }

        // 3. Worksheets with styles & column widths
        val sheetEntries = zf.entries().toList()
            .filter { !it.isDirectory && it.name.startsWith("xl/worksheets/sheet") && it.name.endsWith(".xml") }
            .sortedBy { DIGITS_RE.find(it.name)?.groupValues?.get(1)?.toIntOrNull() ?: 999 }

        sheetEntries.forEachIndexed { sIdx, entry ->
            val xml = zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))
            val colWidthMap = HashMap<Int, Float>()
            val rows = ArrayList<List<String>>()
            val styleRows = ArrayList<List<SheetCellStyle?>>()
            var curRow = ArrayList<String>()
            var curStyleRow = ArrayList<SheetCellStyle?>()
            var cellType = ""
            var cellStyleIdx = -1
            var cellCol = 0
            var inVal = false
            val valBuf = StringBuilder()

            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT && rows.size < 2000) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (xp.name.substringAfter(':')) {
                        "col" -> {
                            val cMin = (xp.getAttributeValue(null, "min")?.toIntOrNull() ?: 1) - 1
                            val cMax = (xp.getAttributeValue(null, "max")?.toIntOrNull() ?: (cMin + 1)) - 1
                            val w = xp.getAttributeValue(null, "width")?.toFloatOrNull()
                            if (w != null && w > 0f) {
                                val dpW = (w * 7.6f + 16f).coerceIn(44f, 240f)
                                for (c in cMin.coerceAtLeast(0)..cMax.coerceAtMost(40)) colWidthMap[c] = dpW
                            }
                        }
                        "row" -> { curRow = ArrayList(); curStyleRow = ArrayList() }
                        "c" -> {
                            cellType = xp.getAttributeValue(null, "t").orEmpty()
                            cellStyleIdx = xp.getAttributeValue(null, "s")?.toIntOrNull() ?: -1
                            val ref = xp.getAttributeValue(null, "r").orEmpty()
                            cellCol = if (ref.isNotEmpty()) colIndexFromCellRef(ref) else curRow.size
                            valBuf.setLength(0)
                        }
                        "v", "t" -> { inVal = true; valBuf.setLength(0) }
                    }
                    XmlPullParser.TEXT -> if (inVal) valBuf.append(xp.text.orEmpty())
                    XmlPullParser.END_TAG -> when (xp.name.substringAfter(':')) {
                        "v", "t" -> inVal = false
                        "c" -> {
                            val raw = valBuf.toString().trim()
                            val text = when (cellType) {
                                "s" -> raw.toIntOrNull()?.let { shared.getOrNull(it) }.orEmpty()
                                "b" -> if (raw == "1") "TRUE" else "FALSE"
                                else -> raw
                            }
                            val cappedCol = cellCol.coerceAtMost(40)
                            while (curRow.size <= cappedCol) { curRow.add(""); curStyleRow.add(null) }
                            curRow[cappedCol] = text
                            curStyleRow[cappedCol] = cellStyleTable.getOrNull(cellStyleIdx)
                        }
                        "row" -> if (curRow.any { it.isNotEmpty() }) {
                            rows.add(curRow)
                            styleRows.add(curStyleRow)
                        }
                    }
                }
                ev = xp.next()
            }
            if (rows.isNotEmpty()) {
                val maxCols = rows.maxOfOrNull { it.size } ?: 1
                val normRows = rows.map { r -> if (r.size < maxCols) r + List(maxCols - r.size) { "" } else r }
                val normStyles = styleRows.map { r -> if (r.size < maxCols) r + List(maxCols - r.size) { null } else r }
                val colWidths = List(maxCols) { c -> colWidthMap[c] ?: 0f }
                sheets.add(
                    SheetData(
                        name = sheetNames.getOrNull(sIdx) ?: "Sheet ${sIdx + 1}",
                        rows = normRows,
                        cellStyles = normStyles,
                        colWidthsDp = colWidths
                    )
                )
            }
        }
        return sheets
    }
}
