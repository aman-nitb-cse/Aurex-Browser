package com.aurex.browser

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.StringReader
import java.net.URLConnection
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.min

internal enum class FileKind(val label: String) {
    PDF("PDF Document"),
    IMAGE("Image"),
    SVG("Vector Graphic"),
    DOCX("Word Document"),
    XLSX("Spreadsheet"),
    PPTX("Presentation"),
    CSV("Table / CSV"),
    EPUB("EPUB eBook"),
    MARKDOWN("Markdown"),
    HTML("Web Document"),
    CODE("Source Code"),
    TEXT("Text Document"),
    ARCHIVE("Archive"),
    APK("Android Package"),
    BINARY("Binary File")
}

internal data class ResolvedFile(
    val localFile: File,
    val displayName: String,
    val mime: String,
    val ext: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val kind: FileKind,
    val magicLabel: String,
    val isTempCopy: Boolean,
    val originalUri: Uri?
)

internal data class DocSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val fontSizeSp: Float? = null,
    val colorArgb: Int? = null,
    val highlightArgb: Int? = null,
    val fontFamily: Int = RichOfficeParser.FONT_SANS,
    val vertAlign: Int = 0,
    val allCaps: Boolean = false
)

internal data class DocTableCell(
    val text: String,
    val spans: List<DocSpan> = emptyList(),
    val alignment: Int = 0,
    val bgColorArgb: Int? = null,
    val colSpan: Int = 1
)

internal data class DocBlock(
    val text: String,
    val spans: List<DocSpan> = emptyList(),
    val headingLevel: Int = 0,
    val isBullet: Boolean = false,
    val listMarker: String? = null,
    val alignment: Int = 0,
    val indentLeftDp: Float = 0f,
    val indentRightDp: Float = 0f,
    val firstLineIndentDp: Float = 0f,
    val spaceBeforeDp: Float = 0f,
    val spaceAfterDp: Float = 6f,
    val lineHeightMult: Float = 1.44f,
    val lineHeightExactSp: Float? = null,
    val bgColorArgb: Int? = null,
    val hasBottomBorder: Boolean = false,
    val isPageBreak: Boolean = false,
    val isBlankSpacer: Boolean = false,
    val tableRows: List<List<String>> = emptyList(),
    val richTableRows: List<List<DocTableCell>> = emptyList(),
    val image: Bitmap? = null
)

internal data class SheetCellStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val fontSizeSp: Float? = null,
    val fontFamily: Int = RichOfficeParser.FONT_SANS,
    val textColorArgb: Int? = null,
    val bgColorArgb: Int? = null,
    val alignment: Int = -1 // -1=General/Auto, 0=Left, 1=Center, 2=Right
)

internal data class SheetData(
    val name: String,
    val rows: List<List<String>>,
    val cellStyles: List<List<SheetCellStyle?>> = emptyList(),
    val colWidthsDp: List<Float> = emptyList()
)

internal data class SlideBullet(
    val text: String,
    val spans: List<DocSpan> = emptyList(),
    val level: Int = 0,
    val alignment: Int = 0,
    val bulletChar: String? = null,
    val spaceBeforeDp: Float = 0f,
    val spaceAfterDp: Float = 4f,
    val lineHeightMult: Float = 1.38f
)

internal data class SlideData(
    val number: Int,
    val title: String,
    val titleSpans: List<DocSpan> = emptyList(),
    val titleAlign: Int = 0,
    val subtitle: String = "",
    val subtitleSpans: List<DocSpan> = emptyList(),
    val subtitleAlign: Int = 0,
    val bullets: List<SlideBullet> = emptyList(),
    val lines: List<String> = emptyList(),
    val images: List<Bitmap> = emptyList(),
    val tables: List<List<List<String>>> = emptyList(),
    val richTables: List<List<List<DocTableCell>>> = emptyList(),
    val bgColorArgb: Int? = null,
    val notes: String = "",
    val isCoverSlide: Boolean = false,
    val widthPt: Float = 960f,
    val heightPt: Float = 540f,
    val bgGradientColors: List<Int> = emptyList(),
    val bgGradientAngleDeg: Float = 90f,
    val bgImage: Bitmap? = null,
    val bgImageZipPath: String? = null,
    val bgCropL: Int = 0,
    val bgCropT: Int = 0,
    val bgCropR: Int = 0,
    val bgCropB: Int = 0,
    val sourceFilePath: String = "",
    val embeddedFonts: Map<String, String> = emptyMap(),
    val transitionType: String = "none",
    val transitionDir: String = "",
    val transitionDurationMs: Int = 380,
    val elements: List<PptxAccurateEngine.SlideElement> = emptyList()
)

internal data class EpubChapter(
    val title: String,
    val html: String
)

internal data class ArchiveNode(
    val path: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val compressedSize: Long,
    val modifiedMs: Long
)

internal data class ApkDetails(
    val appName: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val icon: Bitmap?,
    val permissions: List<String>,
    val sensitivePermissions: Set<String>
)

internal data class ImageMeta(
    val width: Int,
    val height: Int,
    val isAnimated: Boolean,
    val formatLabel: String
)

internal object FileViewerEngine {
    private val xmlFactory: XmlPullParserFactory by lazy {
        XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
    }
    private val SAFE_NAME_RE = Regex("[\\\\/:*?\"<>|\\r\\n\\t]+")
    private val MULTI_NL_RE = Regex("\n{3,}")
    private val MD_SAFE_TAG_RE = Regex("""&lt;(/?(?:u|sub|sup|mark|del|ins|b|i|strong|em|code))&gt;""", RegexOption.IGNORE_CASE)
    private val MD_BR_RE = Regex("""&lt;br\s*/?&gt;""", RegexOption.IGNORE_CASE)
    private val MD_CODE_RE = Regex("""`([^`]+)`""")
    private val MD_BOLD_IT1_RE = Regex("""\*\*\*([^*]+)\*\*\*""")
    private val MD_BOLD_IT2_RE = Regex("""___([^_]+)___""")
    private val MD_BOLD1_RE = Regex("""\*\*([^*]+)\*\*""")
    private val MD_BOLD2_RE = Regex("""__([^_]+)__""")
    private val MD_IT1_RE = Regex("""\*([^*]+)\*""")
    private val MD_IT2_RE = Regex("""(?<!\w)_([^_]+)_(?!\w)""")
    private val MD_DEL_RE = Regex("""~~([^~]+)~~""")
    private val MD_LINK_RE = Regex("""\[([^\]]+)]\((https?://[^)]+)\)""")
    private val MD_HEADING_RE = Regex("""^(#{1,6})\s+(.+)$""")
    private val MD_TBL_SEP_RE = Regex("""^\|?[\s:|-]+\|?$""")
    private val MD_TASK_RE = Regex("""^[-*]\s+\[([ xX])]\s+(.+)$""")
    private val MD_OL_RE = Regex("""^\d+\.\s+(.+)$""")
    private val IWA_NOISE_RE = Regex("^(Helvetica|Arial|Times|Calibri|Georgia|Avenir|SFPro|Gill|Futura|Verdana|Courier|PTSans|Montserrat|OpenSans|Roboto|en_US|en-US|public\\.|com\\.apple\\.|TSWP|KN|TSP|SFU|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-).*")
    private val HTML_SCRIPT_RE = Regex("""<script[\s\S]*?</script>""", RegexOption.IGNORE_CASE)
    private val HTML_STYLE_RE = Regex("""<style[\s\S]*?</style>""", RegexOption.IGNORE_CASE)
    private val HTML_BLOCK_RE = Regex("""</?(?:p|div|br|li|tr|h[1-6])[^>]*>""", RegexOption.IGNORE_CASE)
    private val HTML_TAG_RE = Regex("""<[^>]+>""")
    private val MULTI_WS_RE = Regex("""\s+""")
    private val EPUB_OPF_RE = Regex("full-path\\s*=\\s*\"([^\"]+)\"")
    private val EPUB_LINK_RE = Regex("""<link\b[^>]*href\s*=\s*["']([^"']+\.css)["'][^>]*/?>""", RegexOption.IGNORE_CASE)
    private val EPUB_IMG_RE = Regex("""(<img\b[^>]*src\s*=\s*["'])([^"']+)(["'][^>]*>)""", RegexOption.IGNORE_CASE)
    private val EPUB_DARK_BG_RE = Regex("""background(?:-color)?\s*:[^;}{]+;?""", RegexOption.IGNORE_CASE)
    private val EPUB_DARK_FG_RE = Regex("""(?<![a-z-])color\s*:\s*(?:#0{3,6}|black|rgb\(\s*0\s*,\s*0\s*,\s*0\s*\))[^;}{]*;?""", RegexOption.IGNORE_CASE)
    private val EPUB_H_TITLE_RE = Regex("""<h[1-3][^>]*>(.*?)</h[1-3]>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val EPUB_TITLE_RE = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val EPUB_HEAD_END_RE = Regex("""</head>""", RegexOption.IGNORE_CASE)
    private val CODE_EXTS = setOf(
        "kt", "kts", "java", "py", "c", "h", "cpp", "hpp", "cc", "cxx", "cs", "go", "rs", "rb", "php",
        "js", "mjs", "cjs", "jsx", "ts", "tsx", "css", "scss", "less", "json", "jsonc", "xml", "yaml",
        "yml", "toml", "ini", "cfg", "conf", "properties", "gradle", "sh", "bash", "zsh", "bat", "ps1",
        "sql", "dart", "swift", "lua", "r", "m", "mm", "pl", "dockerfile", "makefile", "pro", "smali",
        "env", "gitignore", "editorconfig", "vue", "svelte", "graphql", "proto",
        "pem", "pub", "crt", "cer", "csr"
    )
    private val TEXT_EXTS = setOf(
        "txt", "log", "srt", "vtt", "ass", "ssa", "sub", "nfo", "readme", "license", "asc", "diff",
        "patch", "tex", "bib", "vcf", "ics", "m3u", "m3u8", "pls", "opml", "url", "webloc", "rtf"
    )
    private val IMAGE_EXTS = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "ico", "wbmp", "jfif"
    )
    private val ARCHIVE_EXTS = setOf("zip", "jar", "aar", "cbz", "xapk", "apkm", "apks", "war", "ear")
    private val VIDEO_EXTS = setOf("mp4", "m4v", "mkv", "webm", "mov", "avi", "ts", "3gp", "flv", "wmv", "mpg", "mpeg")
    private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "wma", "amr", "mid", "midi")

    private val SENSITIVE_PERMS = setOf(
        "READ_SMS", "SEND_SMS", "RECEIVE_SMS", "READ_CALL_LOG", "WRITE_CALL_LOG", "PROCESS_OUTGOING_CALLS",
        "READ_CONTACTS", "WRITE_CONTACTS", "ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION",
        "ACCESS_BACKGROUND_LOCATION", "RECORD_AUDIO", "CAMERA", "READ_PHONE_STATE", "CALL_PHONE",
        "MANAGE_EXTERNAL_STORAGE", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE",
        "REQUEST_INSTALL_PACKAGES", "SYSTEM_ALERT_WINDOW", "BIND_ACCESSIBILITY_SERVICE",
        "QUERY_ALL_PACKAGES", "READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_MEDIA_AUDIO"
    )

    fun isVideoExtOrMime(ext: String, mime: String): Boolean =
        ext in VIDEO_EXTS || mime.startsWith("video/", ignoreCase = true)

    fun isAudioExtOrMime(ext: String, mime: String): Boolean =
        ext in AUDIO_EXTS || mime.startsWith("audio/", ignoreCase = true)

    fun resolveSource(ctx: Context, uri: Uri, hintMime: String?, hintTitle: String?): ResolvedFile? {
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        var name = hintTitle?.trim().orEmpty()
        var size = -1L
        var lastMod = System.currentTimeMillis()
        var resolvedMime = hintMime?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()

        val directFile: File? = when (scheme) {
            "file" -> uri.path?.let { File(it) }?.takeIf { it.isFile && it.canRead() }
            "" -> uri.path?.let { File(it) }?.takeIf { it.isFile && it.canRead() }
            else -> null
        }

        val localFile: File
        val isTemp: Boolean
        if (directFile != null) {
            localFile = directFile
            isTemp = false
            if (name.isEmpty()) name = directFile.name
            size = directFile.length()
            lastMod = directFile.lastModified()
        } else {
            runCatching {
                ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                        if (nIdx >= 0 && name.isEmpty()) name = c.getString(nIdx).orEmpty().trim()
                        if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
                    }
                }
            }
            if (resolvedMime.isEmpty() || resolvedMime == "*/*" || resolvedMime == "application/octet-stream") {
                runCatching { ctx.contentResolver.getType(uri) }
                    .getOrNull()?.substringBefore(';')?.trim()?.lowercase(Locale.US)
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { resolvedMime = it }
            }
            if (name.isEmpty()) {
                val seg = uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
                name = seg.ifEmpty { "shared_file" }
            }
            // Append extension from MIME if missing so viewers & Share preserve type
            if (!name.contains('.') && resolvedMime.isNotEmpty() && resolvedMime != "*/*" && resolvedMime != "application/octet-stream") {
                val fromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(resolvedMime)
                if (!fromMime.isNullOrBlank()) name = "$name.$fromMime"
            }
            val safeName = name.replace(SAFE_NAME_RE, "_").take(110).ifBlank { "file" }
            val cacheDir = File(ctx.cacheDir, "viewer_tmp").apply { mkdirs() }
            val out = File(cacheDir, "${System.currentTimeMillis()}_$safeName")
            val copied = runCatching {
                ctx.contentResolver.openInputStream(uri)?.use { ins ->
                    FileOutputStream(out).use { fos ->
                        val buf = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val r = ins.read(buf)
                            if (r <= 0) break
                            fos.write(buf, 0, r)
                            total += r
                        }
                        total
                    }
                } ?: -1L
            }.getOrDefault(-1L)
            if (copied < 0L || !out.isFile) {
                runCatching { out.delete() }
                return null
            }
            localFile = out
            isTemp = true
            size = out.length()
            lastMod = out.lastModified()
        }

        val ext = name.substringAfterLast('.', "").lowercase(Locale.US).takeIf { '.' in name } ?: ""
        if (resolvedMime.isEmpty() || resolvedMime == "*/*" || resolvedMime == "application/octet-stream") {
            val mapped = if (ext.isNotEmpty()) MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) else null
            resolvedMime = mapped ?: URLConnection.guessContentTypeFromName(name) ?: "application/octet-stream"
        }

        val magic = sniffMagic(localFile)
        var effectiveFile = localFile
        var effectiveIsTemp = isTemp
        var kind = classifyKind(localFile, ext, resolvedMime, magic)
        var magicShown = magic

        // Apple Keynote (.key): if the package bundles `QuickLook/Preview.pdf`, render those exact pixel-perfect slides as PDF!
        if ((ext == "key" || resolvedMime.contains("keynote", true)) && isZipContainer(localFile)) {
            magicShown = "Apple Keynote Presentation"
            val previewPdf = extractKeynotePreviewPdf(ctx, localFile)
            if (previewPdf != null) {
                if (isTemp && localFile.exists()) runCatching { localFile.delete() }
                effectiveFile = previewPdf
                effectiveIsTemp = true
                kind = FileKind.PDF
            } else {
                kind = FileKind.PPTX
            }
        }

        return ResolvedFile(
            localFile = effectiveFile,
            displayName = name.ifBlank { localFile.name },
            mime = resolvedMime,
            ext = ext,
            sizeBytes = if (size >= 0L) size else localFile.length(),
            lastModified = lastMod,
            kind = kind,
            magicLabel = magicShown,
            isTempCopy = effectiveIsTemp,
            originalUri = uri
        )
    }

    fun resolvePlainText(ctx: Context, text: String, title: String?): ResolvedFile? {
        val cacheDir = File(ctx.cacheDir, "viewer_tmp").apply { mkdirs() }
        val safeTitle = title?.trim()?.takeIf { it.isNotBlank() }?.replace(SAFE_NAME_RE, "_")?.take(60)
            ?: "shared_note.txt"
        val finalName = if ('.' in safeTitle) safeTitle else "$safeTitle.txt"
        val out = File(cacheDir, "${System.currentTimeMillis()}_$finalName")
        return runCatching {
            out.writeText(text, Charsets.UTF_8)
            val isJson = text.trimStart().let { it.startsWith("{") || it.startsWith("[") }
            val ext = if (isJson) "json" else "txt"
            ResolvedFile(
                localFile = out,
                displayName = finalName,
                mime = if (isJson) "application/json" else "text/plain",
                ext = ext,
                sizeBytes = out.length(),
                lastModified = out.lastModified(),
                kind = if (isJson) FileKind.CODE else FileKind.TEXT,
                magicLabel = if (isJson) "UTF-8 JSON Text" else "UTF-8 Plain Text",
                isTempCopy = true,
                originalUri = null
            )
        }.getOrNull()
    }

    fun cleanStaleTempFiles(ctx: Context) {
        val dir = File(ctx.cacheDir, "viewer_tmp")
        if (!dir.isDirectory) return
        val cutoff = System.currentTimeMillis() - 2L * 3_600_000L
        dir.listFiles()?.forEach { f ->
            if (f.lastModified() < cutoff) runCatching { f.deleteRecursively() }
        }
    }

    private fun sniffMagic(file: File): String {
        val head = ByteArray(64)
        val n = runCatching {
            FileInputStream(file).use { it.read(head) }
        }.getOrDefault(0)
        if (n <= 0) return "Empty file"
        fun eq(off: Int, vararg bytes: Int): Boolean {
            if (off + bytes.size > n) return false
            for (i in bytes.indices) if ((head[off + i].toInt() and 0xFF) != bytes[i]) return false
            return true
        }
        return when {
            eq(0, 0x25, 0x50, 0x44, 0x46) -> "PDF Document (%PDF)"
            eq(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "PNG Image"
            eq(0, 0xFF, 0xD8, 0xFF) -> "JPEG Image"
            eq(0, 0x47, 0x49, 0x46, 0x38) -> "GIF Image"
            eq(0, 0x52, 0x49, 0x46, 0x46) && n >= 12 && eq(8, 0x57, 0x45, 0x42, 0x50) -> "WebP Image"
            eq(0, 0x42, 0x4D) -> "BMP Image"
            eq(0, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) -> "Microsoft Office Document (OLE2)"
            eq(0, 0x50, 0x4B, 0x03, 0x04) || eq(0, 0x50, 0x4B, 0x05, 0x06) -> "ZIP / Container (PK)"
            eq(0, 0x1F, 0x8B) -> "GZIP Archive"
            eq(0, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> "7-Zip Archive"
            eq(0, 0x52, 0x61, 0x72, 0x21) -> "RAR Archive"
            eq(0, 0x7F, 0x45, 0x4C, 0x46) -> "ELF Native Binary"
            eq(0, 0x53, 0x51, 0x4C, 0x69, 0x74, 0x65) -> "SQLite Database"
            eq(0, 0x4D, 0x5A) -> "Windows Executable (PE)"
            eq(0, 0x64, 0x65, 0x78, 0x0A) -> "Android DEX Bytecode"
            eq(4, 0x66, 0x74, 0x79, 0x70) -> "ISO BMFF Media (MP4/HEIC)"
            eq(0, 0x1A, 0x45, 0xDF, 0xA3) -> "Matroska / WebM Media"
            eq(0, 0x49, 0x44, 0x33) || eq(0, 0xFF, 0xFB) -> "MP3 Audio"
            eq(0, 0x66, 0x4C, 0x61, 0x43) -> "FLAC Audio"
            eq(0, 0x4F, 0x67, 0x67, 0x53) -> "Ogg Media"
            eq(0, 0x7B, 0x5C, 0x72, 0x74, 0x66) -> "Rich Text Format (RTF)"
            looksLikeUtf8Text(head, n) -> "UTF-8 Text"
            else -> "Binary Data"
        }
    }

    private fun looksLikeUtf8Text(buf: ByteArray, len: Int): Boolean {
        if (len <= 0) return false
        var bad = 0
        for (i in 0 until len) {
            val b = buf[i].toInt() and 0xFF
            if (b == 0) return false
            if (b < 0x09 || (b in 0x0E..0x1F)) bad++
        }
        return bad * 10 <= len
    }

    private fun classifyKind(file: File, ext: String, mime: String, magic: String): FileKind {
        when (ext) {
            "pdf" -> return FileKind.PDF
            "svg" -> return FileKind.SVG
            "apk" -> return FileKind.APK
            "docx", "doc", "odt", "rtf" -> return FileKind.DOCX
            "xlsx", "xls", "ods" -> return FileKind.XLSX
            "pptx", "ppt", "pps", "odp" -> return FileKind.PPTX
            "key" -> return when {
                isZipContainer(file) -> FileKind.PPTX
                magic == "UTF-8 Text" -> FileKind.CODE
                else -> FileKind.BINARY
            }
            "csv", "tsv" -> return FileKind.CSV
            "epub" -> return FileKind.EPUB
            "md", "markdown" -> return FileKind.MARKDOWN
            "html", "htm", "xhtml", "mht", "mhtml" -> return FileKind.HTML
        }
        if (ext in IMAGE_EXTS) return FileKind.IMAGE
        if (ext in ARCHIVE_EXTS) return FileKind.ARCHIVE
        if (ext in CODE_EXTS) return FileKind.CODE
        if (ext in TEXT_EXTS) return FileKind.TEXT

        // MIME-based detection
        when {
            mime == "application/pdf" -> return FileKind.PDF
            mime == "image/svg+xml" -> return FileKind.SVG
            mime.startsWith("image/") -> return FileKind.IMAGE
            mime == "application/vnd.android.package-archive" -> return FileKind.APK
            mime.contains("wordprocessingml") || mime == "application/msword" || mime == "application/vnd.oasis.opendocument.text" || mime == "application/rtf" || mime == "text/rtf" -> return FileKind.DOCX
            mime.contains("spreadsheetml") || mime == "application/vnd.ms-excel" || mime == "application/vnd.oasis.opendocument.spreadsheet" -> return FileKind.XLSX
            mime.contains("presentationml") || mime == "application/vnd.ms-powerpoint" ||
                mime == "application/vnd.oasis.opendocument.presentation" || mime.contains("keynote", true) -> return FileKind.PPTX
            mime == "text/csv" || mime == "text/tab-separated-values" -> return FileKind.CSV
            mime == "application/epub+zip" -> return FileKind.EPUB
            mime == "text/markdown" -> return FileKind.MARKDOWN
            mime == "text/html" -> return FileKind.HTML
            mime == "application/json" || mime == "application/xml" || mime == "text/xml" ||
                mime.contains("javascript") || mime == "text/css" -> return FileKind.CODE
            mime.startsWith("text/") -> return FileKind.TEXT
            mime == "application/zip" || mime == "application/x-zip-compressed" -> return FileKind.ARCHIVE
        }

        // Magic-byte fallback (even for extension-less or `.bin` files!)
        if (magic.startsWith("PDF")) return FileKind.PDF
        if (magic.contains("Image")) return FileKind.IMAGE
        if (magic.startsWith("Microsoft Office")) {
            val oleSub = Ole2OfficeParser.sniffOle2Kind(file)
            if (oleSub != null) return oleSub
        }
        if (magic.startsWith("ZIP")) {
            val zipSub = sniffZipSubKind(file)
            if (zipSub != null) return zipSub
            return FileKind.ARCHIVE
        }
        if (magic.startsWith("Rich Text")) return FileKind.DOCX
        if (magic == "UTF-8 Text") {
            val snippet = readTextBounded(file, 4096).trimStart()
            return when {
                snippet.startsWith("<svg", true) -> FileKind.SVG
                snippet.startsWith("<!doctype html", true) || snippet.startsWith("<html", true) -> FileKind.HTML
                snippet.startsWith("{") || snippet.startsWith("[") || snippet.startsWith("<?xml", true) -> FileKind.CODE
                else -> FileKind.TEXT
            }
        }
        return FileKind.BINARY
    }

    private fun sniffZipSubKind(file: File): FileKind? = runCatching {
        ZipFile(file).use { zf ->
            when {
                zf.getEntry("AndroidManifest.xml") != null && zf.getEntry("classes.dex") != null -> FileKind.APK
                zf.getEntry("word/document.xml") != null -> FileKind.DOCX
                zf.getEntry("xl/workbook.xml") != null -> FileKind.XLSX
                zf.getEntry("ppt/presentation.xml") != null -> FileKind.PPTX
                zf.getEntry("index.apxl") != null || zf.getEntry("Index/Document.iwa") != null || zf.getEntry("QuickLook/Preview.pdf") != null -> FileKind.PPTX
                zf.getEntry("META-INF/container.xml") != null && zf.getEntry("mimetype") != null -> FileKind.EPUB
                else -> null
            }
        }
    }.getOrNull()

    fun isZipContainer(file: File): Boolean {
        val head = ByteArray(4)
        val n = runCatching { FileInputStream(file).use { it.read(head) } }.getOrDefault(0)
        return n >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
            (head[2] == 0x03.toByte() || head[2] == 0x05.toByte())
    }

    // ── Text, RTF, Code & JSON ───────────────────────────────────────────────

    fun readTextBounded(file: File, maxBytes: Int = 1_500_000): String {
        val len = min(file.length(), maxBytes.toLong()).toInt().coerceAtLeast(0)
        val buf = ByteArray(len)
        var read = 0
        FileInputStream(file).use { fis ->
            while (read < len) {
                val r = fis.read(buf, read, len - read)
                if (r <= 0) break
                read += r
            }
        }
        val raw = String(buf, 0, read, Charsets.UTF_8).removePrefix("\uFEFF")
        return if (file.extension.equals("rtf", true) || raw.startsWith("{\\rtf")) parseRtf(raw) else raw
    }

    private fun parseRtf(raw: String): String {
        val out = StringBuilder(raw.length / 2)
        var i = 0
        val n = raw.length
        var skipDepth = -1
        var depth = 0
        while (i < n) {
            val c = raw[i]
            when (c) {
                '{' -> {
                    depth++
                    val ahead = raw.substring(i + 1, min(n, i + 18))
                    if (skipDepth < 0 && (ahead.startsWith("\\fonttbl") || ahead.startsWith("\\colortbl") ||
                            ahead.startsWith("\\stylesheet") || ahead.startsWith("\\info") ||
                            ahead.startsWith("\\*\\") || ahead.startsWith("\\pict"))
                    ) {
                        skipDepth = depth
                    }
                    i++
                }
                '}' -> {
                    if (skipDepth == depth) skipDepth = -1
                    depth = (depth - 1).coerceAtLeast(0)
                    i++
                }
                '\\' -> {
                    i++
                    if (i >= n) break
                    val nc = raw[i]
                    if (nc == '\'' && i + 2 < n) {
                        val hex = raw.substring(i + 1, i + 3).toIntOrNull(16)
                        if (skipDepth < 0 && hex != null) out.append(hex.toChar())
                        i += 3
                    } else if (nc == '\\' || nc == '{' || nc == '}') {
                        if (skipDepth < 0) out.append(nc)
                        i++
                    } else if (nc == '\n' || nc == '\r') {
                        if (skipDepth < 0) out.append('\n')
                        i++
                    } else {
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
                                "par", "line" -> out.append('\n')
                                "tab" -> out.append("    ")
                                "u" -> if (num != null) out.append((if (num < 0) num + 65536 else num).toChar())
                            }
                        }
                    }
                }
                '\r', '\n' -> i++
                else -> {
                    if (skipDepth < 0) out.append(c)
                    i++
                }
            }
        }
        return out.toString().replace(MULTI_NL_RE, "\n\n").trim()
    }

    fun formatJson(raw: String, pretty: Boolean): String? = runCatching {
        val t = raw.trim()
        when {
            t.startsWith("{") -> if (pretty) JSONObject(t).toString(2) else JSONObject(t).toString()
            t.startsWith("[") -> if (pretty) JSONArray(t).toString(2) else JSONArray(t).toString()
            else -> null
        }
    }.getOrNull()

    private val KEYWORDS = setOf(
        "fun", "val", "var", "class", "object", "interface", "enum", "sealed", "data", "override",
        "private", "public", "protected", "internal", "return", "if", "else", "when", "for", "while",
        "do", "try", "catch", "finally", "throw", "import", "package", "suspend", "inline", "companion",
        "true", "false", "null", "this", "super", "new", "void", "int", "long", "float", "double",
        "boolean", "String", "def", "lambda", "async", "await", "function", "const", "let", "export",
        "from", "default", "switch", "case", "break", "continue", "struct", "impl", "fn", "pub", "use",
        "SELECT", "FROM", "WHERE", "INSERT", "UPDATE", "DELETE", "CREATE", "TABLE", "JOIN", "AND", "OR"
    )

    fun highlightCode(
        text: String,
        ext: String,
        dark: Boolean,
        query: String = "",
        activeMatchIndex: Int = -1
    ): AnnotatedString {
        val kwColor = if (dark) Color(0xFFFF7AB2) else Color(0xFFAF00DB)
        val strColor = if (dark) Color(0xFFFF8170) else Color(0xFFA31515)
        val cmtColor = if (dark) Color(0xFF7F8C98) else Color(0xFF6A737D)
        val numColor = if (dark) Color(0xFFD9C97C) else Color(0xFF098658)
        val keyColor = if (dark) Color(0xFF6BDFFF) else Color(0xFF0451A5)
        val hitBg = if (dark) Color(0x66FF9F0A) else Color(0x66FFCC00)
        val activeHitBg = if (dark) Color(0xDDFF9F0A) else Color(0xDDFF9500)

        val safeText = if (text.length > 160_000) text.take(160_000) else text
        val isJson = ext == "json" || ext == "jsonc"
        val isMarkup = ext == "xml" || ext == "html" || ext == "htm" || ext == "svg"

        return buildAnnotatedString {
            append(safeText)
            val n = safeText.length
            var i = 0
            while (i < n) {
                val c = safeText[i]
                when {
                    c == '/' && i + 1 < n && safeText[i + 1] == '/' -> {
                        val end = safeText.indexOf('\n', i).let { if (it < 0) n else it }
                        addStyle(SpanStyle(color = cmtColor), i, end)
                        i = end
                    }
                    c == '/' && i + 1 < n && safeText[i + 1] == '*' -> {
                        val end = safeText.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                        addStyle(SpanStyle(color = cmtColor), i, end)
                        i = end
                    }
                    c == '#' && (ext == "py" || ext == "sh" || ext == "yaml" || ext == "yml" || ext == "toml" || ext == "properties") -> {
                        val end = safeText.indexOf('\n', i).let { if (it < 0) n else it }
                        addStyle(SpanStyle(color = cmtColor), i, end)
                        i = end
                    }
                    c == '"' || c == '\'' -> {
                        var j = i + 1
                        while (j < n && safeText[j] != c && safeText[j] != '\n') {
                            if (safeText[j] == '\\') j += 2 else j++
                        }
                        if (j < n && safeText[j] == c) j++
                        var nextColon = j
                        while (isJson && nextColon < n && safeText[nextColon] == ' ') nextColon++
                        val isJsonKey = isJson && nextColon < n && safeText[nextColon] == ':'
                        addStyle(SpanStyle(color = if (isJsonKey) keyColor else strColor), i, j)
                        i = j
                    }
                    isMarkup && c == '<' -> {
                        var j = i + 1
                        if (j < n && safeText[j] == '/') j++
                        while (j < n && (safeText[j].isLetterOrDigit() || safeText[j] == '-' || safeText[j] == ':' || safeText[j] == '!')) j++
                        if (j > i + 1) addStyle(SpanStyle(color = kwColor, fontWeight = FontWeight.Medium), i, j)
                        i = j
                    }
                    c.isDigit() && (i == 0 || !safeText[i - 1].isLetterOrDigit()) -> {
                        var j = i + 1
                        while (j < n && (safeText[j].isLetterOrDigit() || safeText[j] == '.' || safeText[j] == '_')) j++
                        addStyle(SpanStyle(color = numColor), i, j)
                        i = j
                    }
                    c.isLetter() || c == '_' -> {
                        var j = i + 1
                        while (j < n && (safeText[j].isLetterOrDigit() || safeText[j] == '_')) j++
                        val word = safeText.substring(i, j)
                        if (word in KEYWORDS) {
                            addStyle(SpanStyle(color = kwColor, fontWeight = FontWeight.SemiBold), i, j)
                        }
                        i = j
                    }
                    else -> i++
                }
            }
            if (query.isNotEmpty()) {
                var pos = 0
                var hits = 0
                while (pos < n && hits < 500) {
                    val idx = safeText.indexOf(query, pos, ignoreCase = true)
                    if (idx < 0) break
                    val isCur = hits == activeMatchIndex
                    addStyle(
                        SpanStyle(
                            background = if (isCur) activeHitBg else hitBg,
                            color = if (isCur) Color.Black else Color.Unspecified,
                            fontWeight = FontWeight.Bold
                        ),
                        idx,
                        idx + query.length
                    )
                    pos = idx + query.length
                    hits++
                }
            }
        }
    }

    // ── Markdown -> High-Fidelity Offline HTML ───────────────────────────────

    fun markdownToHtml(md: String, dark: Boolean, accentHex: String): String {
        val bg = if (dark) "#10141F" else "#FFFFFF"
        val fg = if (dark) "#F2F5FA" else "#12151F"
        val muted = if (dark) "#9AA4B8" else "#5A657A"
        val card = if (dark) "#171C2B" else "#FFFFFF"
        val border = if (dark) "rgba(255,255,255,0.12)" else "rgba(15,23,42,0.10)"

        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        fun inlineFmt(raw: String): String {
            // Preserve safe inline HTML formatting tags (`<u>`, `<sub>`, `<sup>`, `<mark>`, `<br>`)
            var s = esc(raw)
            s = s.replace(MD_SAFE_TAG_RE, "<$1>")
            s = s.replace(MD_BR_RE, "<br/>")
            s = s.replace(MD_CODE_RE, "<code>$1</code>")
            s = s.replace(MD_BOLD_IT1_RE, "<strong><em>$1</em></strong>")
            s = s.replace(MD_BOLD_IT2_RE, "<strong><em>$1</em></strong>")
            s = s.replace(MD_BOLD1_RE, "<strong>$1</strong>")
            s = s.replace(MD_BOLD2_RE, "<strong>$1</strong>")
            s = s.replace(MD_IT1_RE, "<em>$1</em>")
            s = s.replace(MD_IT2_RE, "<em>$1</em>")
            s = s.replace(MD_DEL_RE, "<del>$1</del>")
            s = s.replace(MD_LINK_RE, "<a href=\"$2\">$1</a>")
            return s
        }

        val body = StringBuilder()
        val lines = md.lines()
        var inCode = false
        var inUl = false
        var inOl = false
        fun closeLists() {
            if (inUl) { body.append("</ul>"); inUl = false }
            if (inOl) { body.append("</ol>"); inOl = false }
        }
        var idx = 0
        while (idx < lines.size) {
            val l = lines[idx]
            val t = l.trim()
            if (t.startsWith("```")) {
                closeLists()
                if (!inCode) { body.append("<pre><code>"); inCode = true }
                else { body.append("</code></pre>"); inCode = false }
                idx++; continue
            }
            if (inCode) { body.append(esc(l)).append('\n'); idx++; continue }
            if (t.isEmpty()) { closeLists(); idx++; continue }
            if (t == "---" || t == "***" || t == "___") { closeLists(); body.append("<hr/>"); idx++; continue }
            val hMatch = MD_HEADING_RE.find(t)
            if (hMatch != null) {
                closeLists()
                val lvl = hMatch.groupValues[1].length
                body.append("<h$lvl>").append(inlineFmt(hMatch.groupValues[2])).append("</h$lvl>")
                idx++; continue
            }
            if (t.startsWith(">")) {
                closeLists()
                body.append("<blockquote>").append(inlineFmt(t.removePrefix(">").trim())).append("</blockquote>")
                idx++; continue
            }
            // Markdown table block with real column alignment (`:---`, `:---:`, `---:`)
            if (t.contains('|') && idx + 1 < lines.size && MD_TBL_SEP_RE.matches(lines[idx + 1].trim())) {
                closeLists()
                fun splitRaw(r: String) = r.trim().trim('|').split('|').map { it.trim() }
                val hdrs = splitRaw(t).map { inlineFmt(it) }
                val aligns = splitRaw(lines[idx + 1]).map { sep ->
                    val left = sep.startsWith(":")
                    val right = sep.endsWith(":")
                    when {
                        left && right -> "center"
                        right -> "right"
                        else -> "left"
                    }
                }
                body.append("<div class=\"tbl-wrap\"><table><thead><tr>")
                hdrs.forEachIndexed { cIdx, h ->
                    val al = aligns.getOrElse(cIdx) { "left" }
                    body.append("<th style=\"text-align:$al\">").append(h).append("</th>")
                }
                body.append("</tr></thead><tbody>")
                idx += 2
                while (idx < lines.size && lines[idx].trim().contains('|')) {
                    body.append("<tr>")
                    splitRaw(lines[idx]).forEachIndexed { cIdx, cell ->
                        val al = aligns.getOrElse(cIdx) { "left" }
                        body.append("<td style=\"text-align:$al\">").append(inlineFmt(cell)).append("</td>")
                    }
                    body.append("</tr>")
                    idx++
                }
                body.append("</tbody></table></div>")
                continue
            }
            val taskMatch = MD_TASK_RE.find(t)
            if (taskMatch != null) {
                if (inOl) { body.append("</ol>"); inOl = false }
                if (!inUl) { body.append("<ul class=\"tasks\">"); inUl = true }
                val checked = taskMatch.groupValues[1].equals("x", true)
                val box = if (checked) "<span class=\"chk done\">✓</span>" else "<span class=\"chk\"></span>"
                body.append("<li class=\"task\">$box<span>").append(inlineFmt(taskMatch.groupValues[2])).append("</span></li>")
                idx++; continue
            }
            if (t.startsWith("- ") || t.startsWith("* ") || t.startsWith("• ")) {
                if (inOl) { body.append("</ol>"); inOl = false }
                if (!inUl) { body.append("<ul>"); inUl = true }
                body.append("<li>").append(inlineFmt(t.substring(2).trim())).append("</li>")
                idx++; continue
            }
            val olMatch = MD_OL_RE.find(t)
            if (olMatch != null) {
                if (inUl) { body.append("</ul>"); inUl = false }
                if (!inOl) { body.append("<ol>"); inOl = true }
                body.append("<li>").append(inlineFmt(olMatch.groupValues[1])).append("</li>")
                idx++; continue
            }
            closeLists()
            body.append("<p>").append(inlineFmt(t)).append("</p>")
            idx++
        }
        closeLists()
        if (inCode) body.append("</code></pre>")

        return """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=6,user-scalable=yes">
<style>
*{box-sizing:border-box}body{margin:0;padding:12px 14px 92px;background:$bg;color:$fg;font-family:-apple-system,BlinkMacSystemFont,Roboto,sans-serif;font-size:15.5px;line-height:1.62;word-wrap:break-word}
h1,h2,h3,h4,h5,h6{margin:1.25em 0 .45em;line-height:1.28;font-weight:700;letter-spacing:-.015em}
h1{font-size:1.7em;padding-bottom:.28em;border-bottom:1px solid $border}
h2{font-size:1.38em}h3{font-size:1.15em}h4{font-size:1.03em}
p{margin:.55em 0}
a{color:$accentHex;text-decoration:underline;text-underline-offset:2px}
u{text-decoration:underline;text-underline-offset:2px}
mark{background:rgba(255,204,0,0.34);color:inherit;padding:0 3px;border-radius:3px}
code{font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;font-size:.87em;background:$card;border:1px solid $border;padding:1.5px 5px;border-radius:6px}
pre{background:$card;border:1px solid $border;border-radius:12px;padding:12px 14px;overflow-x:auto;margin:.9em 0;line-height:1.5}
pre code{background:none;border:none;padding:0;font-size:.84em}
blockquote{margin:.85em 0;padding:.4em 0 .4em 14px;border-left:3.5px solid $accentHex;color:$muted}
hr{border:none;border-top:1px solid $border;margin:1.25em 0}
ul,ol{padding-left:1.55em;margin:.55em 0}li{margin:.32em 0}
ul.tasks{list-style:none;padding-left:2px}li.task{display:flex;align-items:flex-start;gap:8px}
.chk{display:inline-flex;align-items:center;justify-content:center;width:16px;height:16px;margin-top:4px;border-radius:4px;border:1.5px solid $muted;font-size:11px;font-weight:700;flex-shrink:0}
.chk.done{background:$accentHex;border-color:$accentHex;color:#fff}
.tbl-wrap{overflow-x:auto;margin:.9em 0;border-radius:12px;border:1px solid $border}
table{width:100%;border-collapse:collapse;font-size:.92em;background:$card}
th,td{padding:9px 11px;border-bottom:1px solid $border;border-right:1px solid $border}
th:last-child,td:last-child{border-right:none}
th{font-weight:700;background:${if (dark) "rgba(255,255,255,0.06)" else "rgba(15,23,42,0.045)"}}
tr:last-child td{border-bottom:none}
</style></head><body>$body</body></html>"""
    }

    // ── Shared Office Image Decoder & Relationship Helpers ───────────────────

    fun decodeImageBytesBounded(bytes: ByteArray, maxDim: Int = if (PerfTier.low) 880 else 1280, darkMode: Boolean = false): Bitmap? {
        if (bytes.size < 18) return null
        // Native EMF / WMF vector metafile detection (Word/PowerPoint embedded charts & diagrams!)
        if (bytes.size >= 88 && bytes[0] == 1.toByte() && bytes[1] == 0.toByte() && bytes[2] == 0.toByte() && bytes[3] == 0.toByte() &&
            bytes[40] == ' '.code.toByte() && bytes[41] == 'E'.code.toByte() && bytes[42] == 'M'.code.toByte() && bytes[43] == 'F'.code.toByte()
        ) {
            return MetafileRenderer.renderEmf(bytes, maxDim, darkMode = darkMode)
        }
        val isPlaceableWmf = bytes.size >= 40 &&
            (bytes[0].toInt() and 0xFF) == 0xD7 && (bytes[1].toInt() and 0xFF) == 0xCD &&
            (bytes[2].toInt() and 0xFF) == 0xC6 && (bytes[3].toInt() and 0xFF) == 0x9A
        val isStdWmf = bytes.size >= 22 &&
            (bytes[0].toInt() and 0xFF) in 1..2 && bytes[1] == 0.toByte() &&
            (bytes[2].toInt() and 0xFF) == 9 && bytes[3] == 0.toByte() &&
            (bytes[4].toInt() and 0xFF) == 0 && (bytes[5].toInt() and 0xFF) in setOf(1, 3)
        if (isPlaceableWmf || isStdWmf) {
            return MetafileRenderer.renderWmf(bytes, maxDim = maxDim, darkMode = darkMode)
        }
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (maxSide / (sample * 2) >= maxDim) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                if (PerfTier.low) inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }.getOrNull()
    }

    /** Wraps a raw Windows DIB (BITMAPINFOHEADER + pixels, as stored in OLE2 BLIP 0xF01F) in a 14-byte BMP header. */
    fun decodeDibBytesBounded(dib: ByteArray, maxDim: Int = if (PerfTier.low) 880 else 1280): Bitmap? {
        if (dib.size < 40) return null
        val hdrSize = (dib[0].toInt() and 0xFF) or ((dib[1].toInt() and 0xFF) shl 8) or
            ((dib[2].toInt() and 0xFF) shl 16) or ((dib[3].toInt() and 0xFF) shl 24)
        if (hdrSize < 40 || hdrSize > dib.size) return null
        val bitCount = (dib[14].toInt() and 0xFF) or ((dib[15].toInt() and 0xFF) shl 8)
        val clrUsed = (dib[32].toInt() and 0xFF) or ((dib[33].toInt() and 0xFF) shl 8) or
            ((dib[34].toInt() and 0xFF) shl 16) or ((dib[35].toInt() and 0xFF) shl 24)
        val paletteEntries = when {
            clrUsed > 0 -> clrUsed
            bitCount in 1..8 -> 1 shl bitCount
            else -> 0
        }
        val pixelOffset = 14 + hdrSize + paletteEntries * 4
        val totalSize = 14 + dib.size
        val bmp = ByteArray(totalSize)
        bmp[0] = 'B'.code.toByte(); bmp[1] = 'M'.code.toByte()
        bmp[2] = (totalSize and 0xFF).toByte()
        bmp[3] = ((totalSize ushr 8) and 0xFF).toByte()
        bmp[4] = ((totalSize ushr 16) and 0xFF).toByte()
        bmp[5] = ((totalSize ushr 24) and 0xFF).toByte()
        bmp[10] = (pixelOffset and 0xFF).toByte()
        bmp[11] = ((pixelOffset ushr 8) and 0xFF).toByte()
        bmp[12] = ((pixelOffset ushr 16) and 0xFF).toByte()
        bmp[13] = ((pixelOffset ushr 24) and 0xFF).toByte()
        System.arraycopy(dib, 0, bmp, 14, dib.size)
        return decodeImageBytesBounded(bmp, maxDim)
    }

    private fun parseZipRels(zf: ZipFile, relsPath: String): Map<String, String> {
        val e = zf.getEntry(relsPath) ?: return emptyMap()
        val out = HashMap<String, String>()
        runCatching {
            val xml = zf.getInputStream(e).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))
            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && xp.name.substringAfter(':') == "Relationship") {
                    val id = xp.getAttributeValue(null, "Id").orEmpty()
                    val target = xp.getAttributeValue(null, "Target").orEmpty()
                    if (id.isNotEmpty() && target.isNotEmpty()) out[id] = target
                }
                ev = xp.next()
            }
        }
        return out
    }

    private fun resolveZipTarget(baseDir: String, target: String): String {
        val clean = target.replace('\\', '/')
        if (clean.startsWith("/")) return clean.trimStart('/')
        val parts = ArrayList<String>()
        if (baseDir.isNotEmpty()) baseDir.trim('/').split('/').filter { it.isNotEmpty() }.forEach { parts.add(it) }
        for (seg in clean.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(seg)
            }
        }
        return parts.joinToString("/")
    }

    private fun decodeZipImage(zf: ZipFile, path: String, maxDim: Int = if (PerfTier.low) 880 else 1280, darkMode: Boolean = false): Bitmap? {
        val entry = zf.getEntry(path) ?: zf.entries().toList().firstOrNull { it.name.equals(path, ignoreCase = true) } ?: return null
        if (entry.isDirectory || entry.size > 16L * 1024L * 1024L) return null
        val bytes = runCatching { zf.getInputStream(entry).use { it.readBytes() } }.getOrNull() ?: return null
        return decodeImageBytesBounded(bytes, maxDim, darkMode)
    }

    // ── Native OOXML / OpenDocument Office Parsers (DOCX / ODT / XLSX / ODS / PPTX / ODP) ──

    // ── Apple Keynote (.key) Extractor (Preview.pdf + index.apxl + modern .iwa Snappy) ──

    private fun extractKeynotePreviewPdf(ctx: Context, keyFile: File): File? = runCatching {
        ZipFile(keyFile).use { zf ->
            val pdfEntry = zf.getEntry("QuickLook/Preview.pdf")
                ?: zf.entries().toList().firstOrNull { !it.isDirectory && it.name.endsWith("Preview.pdf", true) }
                ?: return@runCatching null
            if (pdfEntry.size <= 64L || pdfEntry.size > 40L * 1024L * 1024L) return@runCatching null
            val dir = File(ctx.cacheDir, "viewer_tmp").apply { mkdirs() }
            val out = File(dir, "key_preview_${System.currentTimeMillis()}.pdf")
            zf.getInputStream(pdfEntry).use { ins ->
                FileOutputStream(out).use { fos -> ins.copyTo(fos, 64 * 1024) }
            }
            out.takeIf { it.isFile && it.length() > 64L }
        }
    }.getOrNull()

    /** Decompresses a raw Snappy block (used inside Apple iWork `.iwa` 4-byte framed chunks). */
    private fun decompressSnappyBlock(src: ByteArray, start: Int, len: Int, maxOut: Int = 512 * 1024): ByteArray? = runCatching {
        var pos = start
        val end = start + len
        var outLen = 0
        var shift = 0
        while (pos < end && shift <= 28) {
            val b = src[pos++].toInt() and 0xFF
            outLen = outLen or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        if (outLen <= 0 || outLen > maxOut) return@runCatching null
        val out = ByteArray(outLen)
        var op = 0
        while (pos < end && op < outLen) {
            val tag = src[pos++].toInt() and 0xFF
            when (tag and 0x03) {
                0 -> { // Literal
                    var litLen = (tag ushr 2) + 1
                    if (litLen > 60) {
                        val extraBytes = litLen - 60
                        if (pos + extraBytes > end) return@runCatching null
                        var acc = 0
                        for (k in 0 until extraBytes) acc = acc or ((src[pos++].toInt() and 0xFF) shl (8 * k))
                        litLen = acc + 1
                    }
                    if (pos + litLen > end || op + litLen > outLen) return@runCatching null
                    System.arraycopy(src, pos, out, op, litLen)
                    pos += litLen
                    op += litLen
                }
                1 -> { // Copy 1-byte offset
                    if (pos >= end) return@runCatching null
                    val copyLen = ((tag ushr 2) and 0x07) + 4
                    val offset = ((tag and 0xE0) shl 3) or (src[pos++].toInt() and 0xFF)
                    if (offset <= 0 || offset > op || op + copyLen > outLen) return@runCatching null
                    for (k in 0 until copyLen) { out[op] = out[op - offset]; op++ }
                }
                2 -> { // Copy 2-byte offset
                    if (pos + 2 > end) return@runCatching null
                    val copyLen = (tag ushr 2) + 1
                    val offset = (src[pos].toInt() and 0xFF) or ((src[pos + 1].toInt() and 0xFF) shl 8)
                    pos += 2
                    if (offset <= 0 || offset > op || op + copyLen > outLen) return@runCatching null
                    for (k in 0 until copyLen) { out[op] = out[op - offset]; op++ }
                }
                3 -> { // Copy 4-byte offset
                    if (pos + 4 > end) return@runCatching null
                    val copyLen = (tag ushr 2) + 1
                    val offset = (src[pos].toInt() and 0xFF) or
                        ((src[pos + 1].toInt() and 0xFF) shl 8) or
                        ((src[pos + 2].toInt() and 0xFF) shl 16) or
                        ((src[pos + 3].toInt() and 0xFF) shl 24)
                    pos += 4
                    if (offset <= 0 || offset > op || op + copyLen > outLen) return@runCatching null
                    for (k in 0 until copyLen) { out[op] = out[op - offset]; op++ }
                }
            }
        }
        out.copyOf(op)
    }.getOrNull()

    /** Extracts human-readable text strings from an Apple iWork `.iwa` (Snappy-framed Protobuf) stream. */
    private fun extractIwaReadableStrings(raw: ByteArray): List<String> {
        val decoded = java.io.ByteArrayOutputStream()
        var pos = 0
        while (pos + 4 <= raw.size) {
            val type = raw[pos].toInt() and 0xFF
            val len = (raw[pos + 1].toInt() and 0xFF) or
                ((raw[pos + 2].toInt() and 0xFF) shl 8) or
                ((raw[pos + 3].toInt() and 0xFF) shl 16)
            pos += 4
            if (len <= 0 || pos + len > raw.size) break
            if (type == 0x00) {
                decompressSnappyBlock(raw, pos, len)?.let { decoded.write(it) }
            }
            pos += len
        }
        val payload = decoded.toByteArray()
        if (payload.isEmpty()) return emptyList()

        // Walk protobuf length-delimited strings cleanly and filter out internal font/UUID/identifier strings
        val out = LinkedHashSet<String>()
        var i = 0
        val n = payload.size
        while (i < n && out.size < 40) {
            val b = payload[i].toInt() and 0xFF
            // Protobuf wire type 2 (length-delimited): tag low 3 bits == 2
            if ((b and 0x07) == 2 && (b ushr 3) in 1..15) {
                var p = i + 1
                var sLen = 0
                var sh = 0
                var okVar = true
                while (p < n && sh <= 21) {
                    val vb = payload[p++].toInt() and 0xFF
                    sLen = sLen or ((vb and 0x7F) shl sh)
                    if ((vb and 0x80) == 0) break
                    sh += 7
                    if (sh > 21) okVar = false
                }
                if (okVar && sLen in 3..4000 && p + sLen <= n) {
                    var printable = 0
                    var bad = 0
                    for (k in p until p + sLen) {
                        val c = payload[k].toInt() and 0xFF
                        if (c == 0 || (c < 0x09) || (c in 0x0E..0x1F)) { bad++; break }
                        if (c >= 0x20 || c == 0x0A || c == 0x0D || c == 0x09) printable++
                    }
                    if (bad == 0 && printable * 10 >= sLen * 9) {
                        val str = String(payload, p, sLen, Charsets.UTF_8)
                            .replace('\r', '\n')
                            .replace('\u000B', '\n')
                        for (ln in str.lines()) {
                            val clean = ln.trim()
                            if (clean.length >= 2 && clean.any { it.isLetterOrDigit() } && !IWA_NOISE_RE.matches(clean) &&
                                !clean.endsWith(".jpg", true) && !clean.endsWith(".png", true) && !clean.endsWith(".pdf", true)
                            ) {
                                out.add(clean)
                            }
                        }
                        i = p + sLen
                        continue
                    }
                }
            }
            i++
        }
        return out.toList()
    }

    private fun parseKeynoteZip(zf: ZipFile): List<SlideData> {
        val slides = ArrayList<SlideData>()
        // 1. Legacy Keynote XML (`index.apxl`)
        val apxl = zf.getEntry("index.apxl")
        if (apxl != null) {
            val xml = zf.getInputStream(apxl).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val xp = xmlFactory.newPullParser()
            xp.setInput(StringReader(xml))
            var inSlide = false
            var inP = false
            var slideNum = 0
            val pBuf = StringBuilder()
            val paras = ArrayList<String>()
            var ev = xp.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> when (xp.name.substringAfter(':')) {
                        "slide" -> { inSlide = true; slideNum++; paras.clear() }
                        "p" -> if (inSlide) { inP = true; pBuf.setLength(0) }
                    }
                    XmlPullParser.TEXT -> if (inP) pBuf.append(xp.text.orEmpty())
                    XmlPullParser.END_TAG -> when (xp.name.substringAfter(':')) {
                        "p" -> if (inP) {
                            inP = false
                            val t = pBuf.toString().trim()
                            if (t.isNotEmpty()) paras.add(t)
                        }
                        "slide" -> if (inSlide) {
                            inSlide = false
                            if (paras.isNotEmpty()) {
                                val title = paras.first()
                                val body = paras.drop(1)
                                slides.add(
                                    SlideData(
                                        number = slides.size + 1,
                                        title = title,
                                        bullets = body.map { SlideBullet(it, level = 0) },
                                        lines = body,
                                        isCoverSlide = slides.isEmpty() && body.size <= 2
                                    )
                                )
                            }
                        }
                    }
                }
                ev = xp.next()
            }
            if (slides.isNotEmpty()) return slides
        }

        // 2. Modern iWork `.key`: parse `Index/Slide*.iwa` + `Data/*` images + `preview.jpg` / `QuickLook/Thumbnail.jpg`
        val imgExts = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
        val allEntries = zf.entries().toList().filter { !it.isDirectory }
        val slideIwas = allEntries
            .filter { it.name.startsWith("Index/Slide", true) && it.name.endsWith(".iwa", true) }
            .sortedBy { it.name }
        val dataImgs = allEntries
            .filter { it.name.startsWith("Data/", true) && it.name.substringAfterLast('.', "").lowercase(Locale.US) in imgExts }
            .sortedBy { it.name }
            .take(if (PerfTier.low) 16 else 32)
            .mapNotNull { decodeZipImage(zf, it.name) }

        if (slideIwas.isNotEmpty()) {
            val perSlideImgs = if (dataImgs.isNotEmpty()) maxOf(1, (dataImgs.size + slideIwas.size - 1) / slideIwas.size).coerceAtMost(2) else 0
            var imgCursor = 0
            slideIwas.forEachIndexed { idx, e ->
                val raw = runCatching { zf.getInputStream(e).use { it.readBytes() } }.getOrNull() ?: return@forEachIndexed
                val lines = extractIwaReadableStrings(raw)
                val attachedImgs = if (perSlideImgs > 0 && imgCursor < dataImgs.size) {
                    val slice = dataImgs.subList(imgCursor, min(imgCursor + perSlideImgs, dataImgs.size))
                    imgCursor += slice.size
                    slice
                } else emptyList()
                if (lines.isNotEmpty() || attachedImgs.isNotEmpty()) {
                    val sNo = slides.size + 1
                    val title = lines.firstOrNull().orEmpty().ifBlank { if (attachedImgs.isNotEmpty()) "" else "Slide $sNo" }
                    val body = if (lines.size > 1) lines.drop(1) else emptyList()
                    slides.add(
                        SlideData(
                            number = sNo,
                            title = title,
                            bullets = body.map { SlideBullet(it, level = 0) },
                            lines = body,
                            images = attachedImgs,
                            isCoverSlide = idx == 0 && body.size <= 2
                        )
                    )
                }
            }
        }

        if (slides.isEmpty()) {
            // Fallback to preview.jpg / preview-web.jpg / QuickLook/Thumbnail.jpg + Data images
            val previewImgs = ArrayList<Bitmap>()
            for (cand in listOf("preview.jpg", "preview-web.jpg", "QuickLook/Thumbnail.jpg")) {
                decodeZipImage(zf, cand)?.let { previewImgs.add(it) }
            }
            previewImgs.addAll(dataImgs)
            previewImgs.forEachIndexed { idx, bmp ->
                slides.add(SlideData(number = idx + 1, title = "", images = listOf(bmp)))
            }
        }
        return slides
    }

    // ── High-Fidelity Office Parsers (Delegated to RichOfficeParser + Ole2OfficeParser) ──

    private val docxCache = java.util.LinkedHashMap<String, List<DocBlock>>(4, 0.75f, true)
    private val docxLock = Any()
    private val sheetCache = java.util.LinkedHashMap<String, List<SheetData>>(4, 0.75f, true)
    private val sheetLock = Any()

    private fun docCacheKey(file: File, darkMode: Boolean): String =
        "${file.absolutePath}|${file.lastModified()}|${file.length()}|${if (darkMode) 1 else 0}"

    fun peekCachedDocx(file: File, darkMode: Boolean): List<DocBlock>? = synchronized(docxLock) {
        val hit = docxCache[docCacheKey(file, darkMode)] ?: return@synchronized null
        if (hit.any { it.image?.isRecycled == true }) {
            docxCache.remove(docCacheKey(file, darkMode))
            null
        } else hit
    }

    private fun storeCachedDocx(file: File, darkMode: Boolean, blocks: List<DocBlock>) {
        if (blocks.isEmpty()) return
        synchronized(docxLock) {
            if (docxCache.size >= 3) {
                docxCache.keys.firstOrNull()?.let { docxCache.remove(it) }
            }
            docxCache[docCacheKey(file, darkMode)] = blocks
        }
    }

    fun peekCachedSheets(file: File): List<SheetData>? = synchronized(sheetLock) {
        sheetCache[deckCacheKey(file)]
    }

    fun storeCachedSheets(file: File, sheets: List<SheetData>) {
        if (sheets.isEmpty()) return
        synchronized(sheetLock) {
            if (sheetCache.size >= 3) {
                sheetCache.keys.firstOrNull()?.let { sheetCache.remove(it) }
            }
            sheetCache[deckCacheKey(file)] = sheets
        }
    }

    fun parseDocx(file: File, darkMode: Boolean = false): List<DocBlock> {
        peekCachedDocx(file, darkMode)?.let { return it }
        val parsed = runCatching {
            if (Ole2OfficeParser.isOle2File(file)) {
                return@runCatching Ole2OfficeParser.parseLegacyDoc(file, darkMode)
            }
            if (!isZipContainer(file)) {
                val raw = readTextBoundedRaw(file, 1_200_000)
                if (file.extension.equals("rtf", true) || raw.trimStart().startsWith("{\\rtf")) {
                    return@runCatching RichOfficeParser.parseRtfRich(raw)
                }
                val plain = if (raw.trimStart().startsWith("<")) {
                    raw.replace(HTML_SCRIPT_RE, "")
                        .replace(HTML_STYLE_RE, "")
                        .replace(HTML_BLOCK_RE, "\n")
                        .replace(HTML_TAG_RE, " ")
                        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                } else raw
                return@runCatching plain.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { DocBlock(it) }
            }
            ZipFile(file).use { zf ->
                RichOfficeParser.parseDocxZip(
                    zf = zf,
                    parseRels = ::parseZipRels,
                    resolveTarget = ::resolveZipTarget,
                    decodeImg = { zip, p -> decodeZipImage(zip, p, darkMode = darkMode) },
                    darkMode = darkMode
                )
            }
        }.getOrDefault(emptyList())
        if (parsed.isNotEmpty()) storeCachedDocx(file, darkMode, parsed)
        return parsed
    }

    private fun readTextBoundedRaw(file: File, maxBytes: Int = 1_200_000): String {
        val len = min(file.length(), maxBytes.toLong()).toInt().coerceAtLeast(0)
        val buf = ByteArray(len)
        var read = 0
        FileInputStream(file).use { fis ->
            while (read < len) {
                val r = fis.read(buf, read, len - read)
                if (r <= 0) break
                read += r
            }
        }
        return String(buf, 0, read, Charsets.UTF_8).removePrefix("\uFEFF")
    }

    fun parseXlsx(file: File): List<SheetData> {
        peekCachedSheets(file)?.let { return it }
        val parsed = runCatching {
            if (Ole2OfficeParser.isOle2File(file)) {
                return@runCatching Ole2OfficeParser.parseLegacyXls(file)
            }
            ZipFile(file).use { zf -> RichOfficeParser.parseXlsxZip(zf) }
        }.getOrDefault(emptyList())
        if (parsed.isNotEmpty()) storeCachedSheets(file, parsed)
        return parsed
    }

    fun parseCsv(raw: String, isTsv: Boolean): SheetData {
        val delim = if (isTsv) '\t' else ','
        val rows = ArrayList<List<String>>()
        val cur = ArrayList<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        val n = min(raw.length, 600_000)
        while (i < n && rows.size < 2000) {
            val c = raw[i]
            when {
                inQuotes -> {
                    if (c == '"') {
                        if (i + 1 < n && raw[i + 1] == '"') { cell.append('"'); i++ }
                        else inQuotes = false
                    } else cell.append(c)
                }
                c == '"' -> inQuotes = true
                c == delim -> { cur.add(cell.toString().trim()); cell.setLength(0) }
                c == '\n' -> {
                    cur.add(cell.toString().trim()); cell.setLength(0)
                    if (cur.any { it.isNotEmpty() }) rows.add(cur.toList())
                    cur.clear()
                }
                c == '\r' -> Unit
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || cur.isNotEmpty()) {
            cur.add(cell.toString().trim())
            if (cur.any { it.isNotEmpty() }) rows.add(cur.toList())
        }
        val maxCols = rows.maxOfOrNull { it.size } ?: 1
        val norm = rows.map { r -> if (r.size < maxCols) r + List(maxCols - r.size) { "" } else r }
        return SheetData(if (isTsv) "TSV Table" else "CSV Table", norm)
    }

    private val slideDeckCache = java.util.LinkedHashMap<String, List<SlideData>>(4, 0.75f, true)
    private val slideDeckLock = Any()

    private fun deckCacheKey(file: File): String =
        "${file.absolutePath}|${file.lastModified()}|${file.length()}"

    fun peekCachedSlides(file: File): List<SlideData>? = synchronized(slideDeckLock) {
        slideDeckCache[deckCacheKey(file)]
    }

    private fun storeCachedSlides(file: File, slides: List<SlideData>) {
        if (slides.isEmpty()) return
        synchronized(slideDeckLock) {
            if (slideDeckCache.size >= 3) {
                val eldest = slideDeckCache.keys.firstOrNull()
                if (eldest != null) slideDeckCache.remove(eldest)
            }
            slideDeckCache[deckCacheKey(file)] = slides
        }
    }

    /** Instant progressive PPT/PPTX parser: emits Slide 1-3 in ~15-30ms, decodes images lazily on demand! */
    fun parsePptxProgressive(
        file: File,
        cacheDir: File? = null,
        onProgress: ((List<SlideData>) -> Unit)? = null
    ): List<SlideData> {
        peekCachedSlides(file)?.let { cached ->
            onProgress?.invoke(cached)
            return cached
        }
        val parsed = runCatching {
            if (Ole2OfficeParser.isOle2File(file)) {
                return@runCatching Ole2OfficeParser.parseLegacyPpt(file)
            }
            ZipFile(file).use { zf ->
                if (zf.getEntry("ppt/presentation.xml") == null &&
                    (zf.getEntry("index.apxl") != null || zf.getEntry("Index/Document.iwa") != null ||
                        file.extension.equals("key", true))
                ) {
                    return@runCatching parseKeynoteZip(zf)
                }
                val accurate = if (zf.getEntry("ppt/presentation.xml") != null) {
                    runCatching {
                        PptxAccurateEngine.parse(
                            zf = zf,
                            parseRels = ::parseZipRels,
                            resolveTarget = ::resolveZipTarget,
                            decodeImg = { zip, p -> decodeZipImage(zip, p) },
                            sourceFilePath = file.absolutePath,
                            fontCacheDir = cacheDir,
                            onProgress = onProgress
                        )
                    }.getOrDefault(emptyList())
                } else emptyList()
                if (accurate.isNotEmpty()) accurate
                else RichOfficeParser.parsePptxZip(
                    zf = zf,
                    parseRels = ::parseZipRels,
                    resolveTarget = ::resolveZipTarget,
                    decodeImg = { zip, p -> decodeZipImage(zip, p) }
                )
            }
        }.getOrDefault(emptyList())
        if (parsed.isNotEmpty()) storeCachedSlides(file, parsed)
        onProgress?.invoke(parsed)
        return parsed
    }

    fun parsePptx(file: File, cacheDir: File? = null): List<SlideData> =
        parsePptxProgressive(file, cacheDir, null)

    // ── EPUB eBook Parser ────────────────────────────────────────────────────

    fun parseEpub(file: File, dark: Boolean, accentHex: String): List<EpubChapter> = runCatching {
        val chapters = ArrayList<EpubChapter>()
        ZipFile(file).use { zf ->
            var opfPath = ""
            zf.getEntry("META-INF/container.xml")?.let { ce ->
                val cXml = zf.getInputStream(ce).bufferedReader(Charsets.UTF_8).use { it.readText() }
                opfPath = EPUB_OPF_RE.find(cXml)?.groupValues?.get(1).orEmpty()
            }
            val opfDir = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            val manifest = HashMap<String, String>()
            val spineIds = ArrayList<String>()
            if (opfPath.isNotEmpty()) {
                zf.getEntry(opfPath)?.let { oe ->
                    val oXml = zf.getInputStream(oe).bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val xp = xmlFactory.newPullParser()
                    xp.setInput(StringReader(oXml))
                    var ev = xp.eventType
                    while (ev != XmlPullParser.END_DOCUMENT) {
                        if (ev == XmlPullParser.START_TAG) {
                            when (xp.name.substringAfter(':')) {
                                "item" -> {
                                    val id = xp.getAttributeValue(null, "id").orEmpty()
                                    val href = xp.getAttributeValue(null, "href").orEmpty()
                                    if (id.isNotEmpty() && href.isNotEmpty()) manifest[id] = href
                                }
                                "itemref" -> {
                                    val idref = xp.getAttributeValue(null, "idref").orEmpty()
                                    if (idref.isNotEmpty()) spineIds.add(idref)
                                }
                            }
                        }
                        ev = xp.next()
                    }
                }
            }
            val orderedPaths = if (spineIds.isNotEmpty()) {
                spineIds.mapNotNull { id -> manifest[id]?.let { opfDir + it.substringBefore('#') } }.distinct()
            } else {
                zf.entries().toList()
                    .filter { !it.isDirectory && (it.name.endsWith(".xhtml", true) || it.name.endsWith(".html", true) || it.name.endsWith(".htm", true)) }
                    .sortedBy { it.name }
                    .map { it.name }
            }
            val bg = if (dark) "#10141F" else "#FFFFFF"
            val fg = if (dark) "#F2F5FA" else "#12151F"
            // Clean non-destructive base defaults: preserves the book's own bold, italic, underline, font-family, alignment & spacing!
            val baseCss = """<style>html,body{margin:0;padding:16px 18px 92px;background:$bg!important;color:$fg!important;font-family:Georgia,serif;font-size:16.5px;line-height:1.68;word-wrap:break-word}img,svg{max-width:100%!important;height:auto!important;border-radius:8px}a{color:$accentHex}table{max-width:100%;border-collapse:collapse}pre,code{font-family:ui-monospace,Menlo,Consolas,monospace;white-space:pre-wrap}</style>"""
            val cssCache = HashMap<String, String>()

            orderedPaths.take(120).forEachIndexed { idx, path ->
                val e = zf.getEntry(path) ?: return@forEachIndexed
                val chDir = path.substringBeforeLast('/', "")
                var rawHtml = zf.getInputStream(e).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val plain = rawHtml.replace(HTML_SCRIPT_RE, "")
                    .replace(HTML_STYLE_RE, "")
                    .replace(HTML_TAG_RE, " ")
                    .replace(MULTI_WS_RE, " ")
                    .trim()
                if (plain.length < 10) return@forEachIndexed

                // Inline chapter CSS stylesheets from the EPUB archive so original typography & spacing render 100% offline!
                val inlinedCss = StringBuilder()
                for (m in EPUB_LINK_RE.findAll(rawHtml)) {
                    val cssPath = resolveZipTarget(chDir, m.groupValues[1].substringBefore('#'))
                    val cssText = cssCache.getOrPut(cssPath) {
                        zf.getEntry(cssPath)?.let { ce ->
                            runCatching { zf.getInputStream(ce).bufferedReader(Charsets.UTF_8).use { it.readText() } }.getOrDefault("")
                        }.orEmpty()
                    }
                    if (cssText.isNotEmpty()) {
                        // Strip explicit page background/dark-text clashes in dark mode while preserving fonts, weights, indents & margins
                        val safeCss = if (dark) {
                            cssText.replace(EPUB_DARK_BG_RE, "")
                                .replace(EPUB_DARK_FG_RE, "")
                        } else cssText
                        inlinedCss.append("<style>").append(safeCss).append("</style>")
                    }
                }
                // Inline small/medium chapter images as base64 data URIs so embedded book illustrations render cleanly offline!
                var imgInlined = 0
                rawHtml = EPUB_IMG_RE.replace(rawHtml) { m ->
                    val srcVal = m.groupValues[2]
                    if (imgInlined >= 12 || srcVal.startsWith("data:", true) || srcVal.startsWith("http", true)) {
                        m.value
                    } else {
                        val imgPath = resolveZipTarget(chDir, srcVal.substringBefore('#'))
                        val imgEntry = zf.getEntry(imgPath)
                        if (imgEntry != null && !imgEntry.isDirectory && imgEntry.size in 16L..1_500_000L) {
                            val bytes = runCatching { zf.getInputStream(imgEntry).use { it.readBytes() } }.getOrNull()
                            if (bytes != null) {
                                imgInlined++
                                val extL = imgPath.substringAfterLast('.', "").lowercase(Locale.US)
                                val mime = when (extL) {
                                    "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"; "svg" -> "image/svg+xml"
                                    else -> "image/jpeg"
                                }
                                val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                                "${m.groupValues[1]}data:$mime;base64,$b64${m.groupValues[3]}"
                            } else m.value
                        } else m.value
                    }
                }

                val hTitle = EPUB_H_TITLE_RE
                    .find(rawHtml)?.groupValues?.get(1)?.replace(HTML_TAG_RE, "")?.trim()
                    ?: EPUB_TITLE_RE
                        .find(rawHtml)?.groupValues?.get(1)?.trim()
                val title = hTitle?.takeIf { it.isNotBlank() && it.length <= 80 } ?: "Chapter ${idx + 1}"
                val headInject = "$baseCss$inlinedCss"
                val themedHtml = if (rawHtml.contains("</head>", true)) {
                    rawHtml.replace(EPUB_HEAD_END_RE, "$headInject</head>")
                } else {
                    "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=6,user-scalable=yes\">$headInject</head><body>$rawHtml</body></html>"
                }
                chapters.add(EpubChapter(title, themedHtml))
            }
        }
        chapters
    }.getOrDefault(emptyList())

    // ── Archive Inspector & Safe Extractor ───────────────────────────────────

    fun listArchive(file: File): List<ArchiveNode> = runCatching {
        val out = ArrayList<ArchiveNode>()
        ZipFile(file).use { zf ->
            val en = zf.entries()
            while (en.hasMoreElements()) {
                val e: ZipEntry = en.nextElement()
                val cleanPath = e.name.trimEnd('/')
                if (cleanPath.isEmpty()) continue
                val base = cleanPath.substringAfterLast('/')
                out.add(
                    ArchiveNode(
                        path = e.name,
                        name = base,
                        isDir = e.isDirectory,
                        size = e.size.coerceAtLeast(0L),
                        compressedSize = e.compressedSize.coerceAtLeast(0L),
                        modifiedMs = e.time
                    )
                )
            }
        }
        out.sortedWith(compareBy<ArchiveNode>({ !it.isDir }, { it.path.lowercase(Locale.US) }))
    }.getOrDefault(emptyList())

    fun extractArchiveEntryToTemp(ctx: Context, archiveFile: File, entryPath: String): File? = runCatching {
        val safeName = entryPath.substringAfterLast('/').replace(SAFE_NAME_RE, "_").ifBlank { "entry" }
        val outDir = File(ctx.cacheDir, "viewer_tmp/zip_${archiveFile.name.hashCode()}").apply { mkdirs() }
        val out = File(outDir, safeName)
        ZipFile(archiveFile).use { zf ->
            val e = zf.getEntry(entryPath) ?: return@runCatching null
            if (e.isDirectory) return@runCatching null
            zf.getInputStream(e).use { ins ->
                FileOutputStream(out).use { fos -> ins.copyTo(fos, 64 * 1024) }
            }
        }
        out.takeIf { it.isFile }
    }.getOrNull()

    fun extractArchiveAllToDownloads(ctx: Context, archiveFile: File, displayName: String): Pair<Int, String> {
        val folderBase = displayName.substringBeforeLast('.').replace(SAFE_NAME_RE, "_").ifBlank { "Archive" }
        val root = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "AurexBrowser/$folderBase"
        )
        val targetRoot = runCatching {
            if (!root.exists()) root.mkdirs()
            if (root.canWrite()) root else File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir, folderBase).apply { mkdirs() }
        }.getOrElse {
            File(ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir, folderBase).apply { mkdirs() }
        }
        val canonicalRoot = targetRoot.canonicalPath + File.separator
        var count = 0
        runCatching {
            ZipFile(archiveFile).use { zf ->
                val en = zf.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    val dest = File(targetRoot, e.name)
                    if (!dest.canonicalPath.startsWith(canonicalRoot)) continue // Zip-Slip guard!
                    if (e.isDirectory) {
                        dest.mkdirs()
                    } else {
                        dest.parentFile?.mkdirs()
                        zf.getInputStream(e).use { ins ->
                            FileOutputStream(dest).use { fos -> ins.copyTo(fos, 64 * 1024) }
                        }
                        count++
                    }
                }
            }
        }
        return count to targetRoot.absolutePath
    }

    // ── APK Inspector ────────────────────────────────────────────────────────

    @Suppress("DEPRECATION")
    fun inspectApk(ctx: Context, file: File): ApkDetails? = runCatching {
        val pm = ctx.packageManager
        val flags = PackageManager.GET_PERMISSIONS
        val info: PackageInfo = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageArchiveInfo(file.absolutePath, flags)
        } ?: return@runCatching null

        val appInfo = info.applicationInfo
        if (appInfo != null) {
            appInfo.sourceDir = file.absolutePath
            appInfo.publicSourceDir = file.absolutePath
        }
        val appName = runCatching { appInfo?.let { pm.getApplicationLabel(it).toString() } }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: info.packageName
        val iconBmp: Bitmap? = runCatching {
            val dr = appInfo?.let { pm.getApplicationIcon(it) } ?: return@runCatching null
            if (dr is BitmapDrawable && dr.bitmap != null) dr.bitmap
            else {
                val w = dr.intrinsicWidth.coerceIn(72, 192)
                val h = dr.intrinsicHeight.coerceIn(72, 192)
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
                    val c = Canvas(bmp)
                    dr.setBounds(0, 0, w, h)
                    dr.draw(c)
                }
            }
        }.getOrNull()
        val vCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        val minSdk = if (Build.VERSION.SDK_INT >= 24) (appInfo?.minSdkVersion ?: 0) else 0
        val targetSdk = appInfo?.targetSdkVersion ?: 0
        val perms = info.requestedPermissions?.toList().orEmpty().distinct().sorted()
        val sens = perms.filter { p -> p.substringAfterLast('.') in SENSITIVE_PERMS }.toSet()

        ApkDetails(
            appName = appName,
            packageName = info.packageName.orEmpty(),
            versionName = info.versionName.orEmpty().ifBlank { "1.0" },
            versionCode = vCode,
            minSdk = minSdk,
            targetSdk = targetSdk,
            icon = iconBmp,
            permissions = perms,
            sensitivePermissions = sens
        )
    }.getOrNull()

    // ── Image Metadata & Save Copy ───────────────────────────────────────────

    fun inspectImage(file: File, ext: String): ImageMeta {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }
        val head = ByteArray(16)
        val n = runCatching { FileInputStream(file).use { it.read(head) } }.getOrDefault(0)
        val isGif = ext == "gif" || (n >= 4 && head[0] == 'G'.code.toByte() && head[1] == 'I'.code.toByte() && head[2] == 'F'.code.toByte())
        val isAnimWebp = ext == "webp" && Build.VERSION.SDK_INT >= 28
        val fmt = (opts.outMimeType?.substringAfter('/')?.uppercase(Locale.US)) ?: ext.uppercase(Locale.US).ifBlank { "IMAGE" }
        return ImageMeta(opts.outWidth.coerceAtLeast(0), opts.outHeight.coerceAtLeast(0), isGif || isAnimWebp, fmt)
    }

    fun decodeImageBounded(file: File, maxDim: Int = 2400): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxSide > 0 && maxSide / (sample * 2) >= maxDim) sample *= 2
        val dec = BitmapFactory.Options().apply {
            inSampleSize = sample
            if (PerfTier.low) inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeFile(file.absolutePath, dec)
    }.getOrNull()

    fun saveCopyToDownloads(ctx: Context, file: File, displayName: String, mime: String): Boolean = runCatching {
        val safeName = displayName.replace(SAFE_NAME_RE, "_").ifBlank { file.name }
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime.ifBlank { "application/octet-stream" })
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AurexBrowser")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return@runCatching false
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                FileInputStream(file).use { ins -> ins.copyTo(out, 64 * 1024) }
            }
            cv.clear()
            cv.put(MediaStore.MediaColumns.IS_PENDING, 0)
            ctx.contentResolver.update(uri, cv, null, null)
            true
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AurexBrowser").apply { mkdirs() }
            var dest = File(dir, safeName)
            var idx = 1
            val base = safeName.substringBeforeLast('.', safeName)
            val ext = safeName.substringAfterLast('.', "").takeIf { '.' in safeName }
            while (dest.exists()) {
                dest = File(dir, if (ext != null) "$base($idx).$ext" else "$base($idx)")
                idx++
            }
            FileInputStream(file).use { ins -> FileOutputStream(dest).use { out -> ins.copyTo(out, 64 * 1024) } }
            true
        }
    }.getOrDefault(false)

}
