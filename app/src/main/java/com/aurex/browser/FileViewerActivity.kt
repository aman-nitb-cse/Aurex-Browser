package com.aurex.browser

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.WindowManager
import android.webkit.WebView
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import kotlin.math.roundToInt
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Aurex Universal File Viewer:
 * Opens ANY file type natively (PDF, Images/GIF/SVG, DOCX/ODT, XLSX/CSV/TSV, PPTX, EPUB,
 * Markdown, HTML, Source Code/JSON/XML/Logs, ZIP/Archives, APKs, and Binary Hex) with full
 * Apple Liquid Glass UI, Share Sheet (`ACTION_SEND`) and Open-With (`ACTION_VIEW`) support.
 */
class FileViewerActivity : ComponentActivity() {
    private var ownedTempFile: File? = null
    private var reloadTick by mutableIntStateOf(0)
    internal var inPresentMode by mutableStateOf(false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        reloadTick++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PerfTier.init(applicationContext)
        Haptics.init(applicationContext)
        AppLang.init(applicationContext)
        val sp = getSharedPreferences("liquid", Context.MODE_PRIVATE)
        val themeMode = sp.getInt("themeMode", ThemeModes.AUTO)
        val initDark = when (themeMode) {
            ThemeModes.LIGHT -> false
            ThemeModes.DARK -> true
            else -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        val fvBarStyle = if (initDark) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = fvBarStyle, navigationBarStyle = fvBarStyle)
        SystemNavBarHelper.apply(
            this, initDark, hideGesturePill = true,
            windowBgArgb = if (initDark) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt()
        )
        val glass = sp.getFloat("glass", 0.86f)
        val hapticsOn = sp.getBoolean("haptics", true)
        val glowOn = sp.getBoolean("glow", true)
        val hapticLvl = sp.getInt("hapticLevel", 3)
        val bgGlow = sp.getFloat("bgGlow", 1.0f)

        Thread { FileViewerEngine.cleanStaleTempFiles(applicationContext) }.apply { isDaemon = true; start() }

        val scrollBridge = ViewerScrollBridge()
        val composeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                AurexTheme(
                    accent = Color(0xFF0A84FF),
                    glass = glass,
                    haptics = hapticsOn,
                    glow = glowOn,
                    mode = themeMode,
                    hapticLevel = hapticLvl,
                    bgGlow = bgGlow,
                    hideGesturePill = true,
                    manageSystemBars = !inPresentMode,
                    darkWindowBgArgb = 0xFF10141F.toInt(),
                    lightWindowBgArgb = 0xFFFFFFFF.toInt()
                ) {
                    androidx.compose.runtime.CompositionLocalProvider(LocalViewerScrollBridge provides scrollBridge) {
                        FileViewerScreen(
                            intent = intent,
                            reloadKey = reloadTick,
                            onTrackTemp = { f -> ownedTempFile = f },
                            onClose = { finish() }
                        )
                    }
                }
            }
        }
        setContentView(ViewerScrollCaptureHost(this, scrollBridge, composeView))
    }

    internal fun syncViewerNavBar() {
        if (inPresentMode) {
            WindowCompat.getInsetsController(window, window.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
            return
        }
        val sp = getSharedPreferences("liquid", Context.MODE_PRIVATE)
        val mode = sp.getInt("themeMode", ThemeModes.AUTO)
        val isDark = when (mode) {
            ThemeModes.LIGHT -> false
            ThemeModes.DARK -> true
            else -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.statusBars())
        SystemNavBarHelper.apply(
            this, isDark, hideGesturePill = true,
            windowBgArgb = if (isDark) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt()
        )
    }

    override fun onResume() {
        super.onResume()
        syncViewerNavBar()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) syncViewerNavBar()
    }

    override fun finish() {
        if (Build.VERSION.SDK_INT >= 34) {
            runCatching { overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, R.anim.aurex_fast_enter, R.anim.aurex_fast_exit) }
        }
        super.finish()
        if (Build.VERSION.SDK_INT < 34) {
            @Suppress("DEPRECATION")
            runCatching { overridePendingTransition(R.anim.aurex_fast_enter, R.anim.aurex_fast_exit) }
        }
    }

    override fun onDestroy() {
        ownedTempFile?.let { f -> if (f.exists()) runCatching { f.delete() } }
        ownedTempFile = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TITLE = "aurex_viewer_title"
        const val EXTRA_MIME = "aurex_viewer_mime"

        fun openFile(ctx: Context, file: File, mime: String? = null, title: String? = null) {
            if (!file.exists()) return
            val i = Intent(ctx, FileViewerActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                val uri = Uri.fromFile(file)
                setDataAndType(uri, mime?.takeIf { it.isNotBlank() } ?: "*/*")
                putExtra(EXTRA_TITLE, title ?: file.name)
                if (!mime.isNullOrBlank()) putExtra(EXTRA_MIME, mime)
                if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val opts = ActivityOptions.makeCustomAnimation(ctx, R.anim.aurex_fast_enter, R.anim.aurex_fast_exit).toBundle()
            runCatching { ctx.startActivity(i, opts) }.onFailure { runCatching { ctx.startActivity(i) } }
        }

    }
}

private val HTML_VIEW_SCRIPT_RE = Regex("""<script[\s\S]*?</script>""", RegexOption.IGNORE_CASE)
private val HTML_VIEW_EVENT_RE = Regex("""\son[a-z]+\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)""", RegexOption.IGNORE_CASE)
private val HTML_VIEW_NOSCALE_RE = Regex("""user-scalable\s*=\s*(?:no|0)""", RegexOption.IGNORE_CASE)
private val HTML_VIEW_MAXSCALE_RE = Regex("""maximum-scale\s*=\s*1(?:\.0+)?(?![0-9])""", RegexOption.IGNORE_CASE)


@Composable
private fun FileViewerScreen(
    intent: Intent?,
    reloadKey: Int,
    onTrackTemp: (File?) -> Unit,
    onClose: () -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val style = LocalGlassStyle.current
    val dark = LocalPalette.current.dark
    val scope = rememberCoroutineScope()
    val scrollBridge = LocalViewerScrollBridge.current

    val instantLocalFile = remember(reloadKey, intent) {
        val i = intent ?: return@remember null
        val u = i.data ?: return@remember null
        val sch = u.scheme?.lowercase(Locale.US).orEmpty()
        if (sch != "file" && sch.isNotEmpty()) return@remember null
        val hintTitle = i.getStringExtra(FileViewerActivity.EXTRA_TITLE) ?: i.getStringExtra(Intent.EXTRA_SUBJECT)
        val hintMime = i.getStringExtra(FileViewerActivity.EXTRA_MIME) ?: i.type
        val rf = runCatching { FileViewerEngine.resolveSource(ctx, u, hintMime, hintTitle) }.getOrNull() ?: return@remember null
        if (FileViewerEngine.isVideoExtOrMime(rf.ext, rf.mime) || FileViewerEngine.isAudioExtOrMime(rf.ext, rf.mime) || rf.kind == FileKind.APK) {
            return@remember null
        }
        rf
    }
    var resolved by remember(reloadKey) { mutableStateOf<ResolvedFile?>(instantLocalFile) }
    var loading by remember(reloadKey) { mutableStateOf(instantLocalFile == null) }
    var loadError by remember(reloadKey) { mutableStateOf<String?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var findStepSeq by remember { mutableIntStateOf(0) }
    var findStepDir by remember { mutableIntStateOf(1) }
    var findActiveIdx by remember { mutableIntStateOf(0) }
    var findTotalCount by remember { mutableIntStateOf(0) }
    var headerMeta by remember(reloadKey) { mutableStateOf<String?>(null) }
    var pdfTotalPages by remember(reloadKey) { mutableIntStateOf(0) }
    var pdfCurrentPage by remember(reloadKey) { mutableIntStateOf(0) }
    var pdfInvertNight by remember(reloadKey) { mutableStateOf(false) }
    var pptxNotesOpen by remember(reloadKey) { mutableStateOf(false) }
    var pptxCurrentHasNotes by remember(reloadKey) { mutableStateOf(false) }
    var presentStartPage by remember(reloadKey) { mutableIntStateOf(0) }
    var presenting by remember(reloadKey) { mutableStateOf(false) }
    var zoomLightboxBmp by remember(reloadKey) { mutableStateOf<Bitmap?>(null) }
    var fontScale by remember { mutableFloatStateOf(1f) }
    var toastMsg by remember { mutableStateOf<String?>(null) }
    var toastSeq by remember { mutableIntStateOf(0) }

    LaunchedEffect(searchOpen) {
        if (!searchOpen) {
            findActiveIdx = 0
            findTotalCount = 0
        }
    }
    LaunchedEffect(searchQuery) {
        if (searchQuery.isEmpty()) {
            findActiveIdx = 0
            findTotalCount = 0
        }
    }

    fun toast(msg: String) {
        toastMsg = msg
        toastSeq++
    }
    LaunchedEffect(toastSeq) {
        if (toastMsg != null) {
            delay(2_200L)
            toastMsg = null
        }
    }

    // Resolve incoming VIEW / SEND intent off the main thread (instant no-op if already pre-resolved!)
    LaunchedEffect(reloadKey) {
        loadError = null
        searchOpen = false
        searchQuery = ""
        findActiveIdx = 0
        findTotalCount = 0
        headerMeta = null
        pdfTotalPages = 0
        pdfCurrentPage = 0
        presentStartPage = 0
        presenting = false
        zoomLightboxBmp = null
        if (instantLocalFile != null) {
            resolved = instantLocalFile
            loading = false
            return@LaunchedEffect
        }
        loading = true
        val i = intent
        if (i == null) {
            loadError = "No file was provided."
            loading = false
            return@LaunchedEffect
        }
        @Suppress("DEPRECATION")
        val streamUri: Uri? = i.data
            ?: (if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else i.getParcelableExtra(Intent.EXTRA_STREAM))
        val hintTitle = i.getStringExtra(FileViewerActivity.EXTRA_TITLE)
            ?: i.getStringExtra(Intent.EXTRA_SUBJECT)
            ?: i.getStringExtra(Intent.EXTRA_TITLE)
        val hintMime = i.getStringExtra(FileViewerActivity.EXTRA_MIME) ?: i.type

        if (streamUri != null) {
            val rf = withContext(Dispatchers.IO) { FileViewerEngine.resolveSource(ctx, streamUri, hintMime, hintTitle) }
            if (rf == null) {
                loadError = "Couldn't read this file. It may have been moved or access was revoked."
                loading = false
                return@LaunchedEffect
            }
            // Seamlessly hand off Video & Audio straight to Aurex Player so 100% of file types work!
            if (FileViewerEngine.isVideoExtOrMime(rf.ext, rf.mime) || FileViewerEngine.isAudioExtOrMime(rf.ext, rf.mime)) {
                MediaTools.playLocal(ctx, rf.localFile, rf.displayName, style.accent.toArgb())
                onClose()
                return@LaunchedEffect
            }
            // APK files always launch Android's Package Installer directly (never open in file viewer)!
            if (rf.kind == FileKind.APK) {
                DownloadManager.installApk(ctx, rf.localFile)
                onClose()
                return@LaunchedEffect
            }
            if (rf.isTempCopy) onTrackTemp(rf.localFile)
            resolved = rf
            loading = false
        } else {
            val sharedText = i.getStringExtra(Intent.EXTRA_TEXT)
            if (!sharedText.isNullOrBlank()) {
                val rf = withContext(Dispatchers.IO) { FileViewerEngine.resolvePlainText(ctx, sharedText, hintTitle) }
                if (rf != null) {
                    if (rf.isTempCopy) onTrackTemp(rf.localFile)
                    resolved = rf
                    loading = false
                } else {
                    loadError = "Couldn't open shared text."
                    loading = false
                }
            } else {
                loadError = "No readable file or text found in this share."
                loading = false
            }
        }
    }

    val rfNow = resolved

    fun shareCurrentFile(rf: ResolvedFile) {
        runCatching {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", rf.localFile)
            val si = Intent(Intent.ACTION_SEND)
                .setType(rf.mime.ifBlank { "*/*" })
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            si.clipData = ClipData.newRawUri("", uri)
            ctx.startActivity(Intent.createChooser(si, "Share ${rf.displayName}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            toast("Could not share file")
        }
    }

    fun openExternal(rf: ResolvedFile) {
        runCatching {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", rf.localFile)
            val vi = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, rf.mime.ifBlank { "*/*" })
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(Intent.createChooser(vi, "Open ${rf.displayName}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            toast("No external app found for this file")
        }
    }

    fun installApk(rf: ResolvedFile) {
        runCatching {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", rf.localFile)
            val ii = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(ii)
        }.onFailure {
            toast("Couldn't launch package installer")
        }
    }

    fun copyToClipboard(text: String, label: String = "Copied") {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("Aurex Viewer", text))
        Haptics.fire(view, Hx.SUCCESS)
        toast(label)
    }

    BackHandler {
        when {
            zoomLightboxBmp != null -> zoomLightboxBmp = null
            presenting -> presenting = false
            showMenu -> showMenu = false
            searchOpen -> { searchOpen = false; searchQuery = "" }
            else -> onClose()
        }
    }

    val effectiveKind = rfNow?.kind
    // Present option ONLY for files with genuinely separate discrete pages (PDF, PPT/PPTX/ODP, EPUB, CBZ)!
    val supportsPresent = effectiveKind in setOf(FileKind.PDF, FileKind.PPTX, FileKind.EPUB) ||
        (effectiveKind == FileKind.ARCHIVE && rfNow?.ext == "cbz")
    val supportsSearch = effectiveKind in setOf(
        FileKind.PDF, FileKind.CODE, FileKind.TEXT, FileKind.MARKDOWN, FileKind.HTML,
        FileKind.DOCX, FileKind.XLSX, FileKind.CSV, FileKind.PPTX, FileKind.EPUB,
        FileKind.ARCHIVE, FileKind.APK
    )

    val supportsZoomText = effectiveKind in setOf(
        FileKind.CODE, FileKind.TEXT, FileKind.DOCX, FileKind.PPTX, FileKind.XLSX, FileKind.CSV, FileKind.EPUB
    )

    if (presenting && rfNow != null && supportsPresent) {
        PresentModeOverlay(
            rf = rfNow,
            initialPage = when (rfNow.kind) {
                FileKind.PDF -> pdfCurrentPage
                FileKind.PPTX -> presentStartPage
                else -> 0
            },
            initialInvertPdf = pdfInvertNight,
            accent = style.accent,
            dark = dark,
            onExit = { lastPage ->
                when (rfNow.kind) {
                    FileKind.PDF -> pdfCurrentPage = lastPage
                    FileKind.PPTX -> presentStartPage = lastPage
                    else -> Unit
                }
                presenting = false
            }
        )
        return
    }

    val hostAct = ctx as? android.app.Activity
    LaunchedEffect(searchOpen, presenting) {
        if (!presenting && hostAct != null) {
            (hostAct as? FileViewerActivity)?.inPresentMode = false
            WindowCompat.getInsetsController(hostAct.window, hostAct.window.decorView)
                .show(WindowInsetsCompat.Type.statusBars())
            if (!searchOpen) {
                SystemNavBarHelper.apply(
                    hostAct, dark, hideGesturePill = true,
                    windowBgArgb = if (dark) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt()
                )
            }
        }
    }
    // Unified DOC-grade calm reading canvas across EVERY document/file format (PDF, PPTX, DOC/DOCX, Sheets, HTML/MD/EPUB/SVG, Code, Image, Archive)
    val viewerBg = when {
        dark -> Color(0xFF10141F)
        effectiveKind in setOf(FileKind.PDF, FileKind.PPTX) -> Color(0xFFF2F4F8)
        else -> Color.White
    }
    val isScrollCapturing = scrollBridge?.capturingScrollShot == true
    Box(Modifier.fillMaxSize().background(viewerBg)) {
        Box(Modifier.fillMaxSize()) {

            Box(Modifier.fillMaxSize().statusBarsPadding()) {
                when {
                    loading -> {
                        ViewerDelayedLoadingHint("Opening file…", topPad = 0.dp)
                    }
                    loadError != null || rfNow == null -> {
                        Box(Modifier.fillMaxSize().padding(top = 74.dp), contentAlignment = Alignment.Center) {
                            EmptyState(
                                icon = AppleIcons.ErrorOutline,
                                title = "Couldn't open file",
                                subtitle = loadError ?: "Unknown file format or unreadable source."
                            )
                        }
                    }
                    else -> {
                        val contentTopPad = 74.dp
                        when (effectiveKind) {
                            FileKind.PDF -> PdfViewerBody(
                                rf = rfNow,
                                topPad = contentTopPad,
                                initialPage = pdfCurrentPage,
                                pageJumpQuery = searchQuery,
                                invertNight = pdfInvertNight,
                                onPageCountKnown = { pdfTotalPages = it },
                                onCurrentPageChanged = { pdfCurrentPage = it }
                            )
                            FileKind.IMAGE -> ImageViewerBody(
                                rf = rfNow,
                                topPad = contentTopPad,
                                accent = style.accent,
                                onToast = ::toast,
                                onShare = { shareCurrentFile(rfNow) },
                                onSetWallpaper = { bmp ->
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) {
                                            val full = CropRect(0f, 0f, 1f, 1f)
                                            StartWallpaper.saveWallpapers(ctx, bmp, full, 0.46f, full, 2.0f, StartWallpaper.dimAlpha(ctx))
                                        }
                                        Haptics.fire(view, if (ok) Hx.SUCCESS else Hx.ERROR)
                                        toast(if (ok) "Applied as Start Page wallpaper" else "Couldn't apply wallpaper")
                                    }
                                }
                            )
                            FileKind.SVG -> HtmlWebViewerBody(
                                html = remember(rfNow.localFile.absolutePath, dark) {
                                    val svg = FileViewerEngine.readTextBounded(rfNow.localFile, 1_000_000)
                                    val bg = if (dark) "#10141F" else "#FFFFFF"
                                    """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=6,user-scalable=yes"><style>html,body{margin:0;padding:16px;min-height:100vh;display:flex;align-items:center;justify-content:center;background:$bg}svg{max-width:100%;height:auto}</style></head><body>$svg</body></html>"""
                                },
                                topPad = contentTopPad,
                                dark = dark
                            )
                            FileKind.DOCX -> DocxViewerBody(
                                rf = rfNow,
                                topPad = contentTopPad,
                                query = searchQuery,
                                findStepSeq = findStepSeq,
                                findStepDir = findStepDir,
                                fontScale = fontScale,
                                accent = style.accent,
                                onFindResult = { cur, tot -> findActiveIdx = cur; findTotalCount = tot },
                                onOpenImage = { zoomLightboxBmp = it },
                                onCopy = ::copyToClipboard
                            )
                            FileKind.XLSX, FileKind.CSV -> SpreadsheetViewerBody(
                                rf = rfNow,
                                topPad = 62.dp,
                                query = searchQuery,
                                findStepSeq = findStepSeq,
                                findStepDir = findStepDir,
                                fontScale = fontScale,
                                accent = style.accent,
                                onHeaderMeta = { headerMeta = it },
                                onFindResult = { cur, tot -> findActiveIdx = cur; findTotalCount = tot },
                                onCopy = ::copyToClipboard
                            )
                            FileKind.PPTX -> PptxViewerBody(
                                rf = rfNow,
                                topPad = contentTopPad,
                                initialSlide = presentStartPage,
                                query = searchQuery,
                                findStepSeq = findStepSeq,
                                findStepDir = findStepDir,
                                hideBottomBar = searchOpen,
                                fontScale = fontScale,
                                accent = style.accent,
                                dark = dark,
                                notesOpen = pptxNotesOpen,
                                onNotesOpenChange = { pptxNotesOpen = it },
                                onHasNotesChanged = { pptxCurrentHasNotes = it },
                                onFindResult = { cur, tot -> findActiveIdx = cur; findTotalCount = tot },
                                onCurrentSlideChanged = { idx -> presentStartPage = idx },
                                onOpenImage = { zoomLightboxBmp = it }
                            )
                            FileKind.EPUB -> EpubViewerBody(
                                rf = rfNow,
                                topPad = contentTopPad,
                                dark = dark,
                                query = searchQuery,
                                findStepSeq = findStepSeq,
                                findStepDir = findStepDir,
                                hideBottomBar = searchOpen,
                                fontScale = fontScale,
                                accent = style.accent,
                                onFindResult = { cur, tot -> findActiveIdx = cur; findTotalCount = tot }
                            )
                            FileKind.MARKDOWN, FileKind.HTML -> RichWebOrSourceBody(
                                rf = rfNow,
                                topPad = contentTopPad,
                                dark = dark,
                                query = searchQuery,
                                findStepSeq = findStepSeq,
                                findStepDir = findStepDir,
                                hideBottomBar = searchOpen,
                                fontScale = fontScale,
                                accent = style.accent,
                                onFindResult = { cur, tot -> findActiveIdx = cur; findTotalCount = tot },
                                onCopy = ::copyToClipboard,
                                onToast = ::toast
                            )
                            FileKind.CODE, FileKind.TEXT -> TextCodeViewerBody(
                                rf = rfNow,
                                topPad = contentTopPad,
                                dark = dark,
                                query = searchQuery,
                                findStepSeq = findStepSeq,
                                findStepDir = findStepDir,
                                hideBottomBar = searchOpen,
                                fontScale = fontScale,
                                accent = style.accent,
                                onFindResult = { cur, tot -> findActiveIdx = cur; findTotalCount = tot },
                                onCopy = ::copyToClipboard,
                                onToast = ::toast
                            )
                            FileKind.ARCHIVE -> ArchiveViewerBody(
                                rf = rfNow,
                                topPad = contentTopPad,
                                query = searchQuery,
                                findStepSeq = findStepSeq,
                                findStepDir = findStepDir,
                                accent = style.accent,
                                onFindResult = { cur, tot -> findActiveIdx = cur; findTotalCount = tot },
                                onOpenEntry = { extracted ->
                                    FileViewerActivity.openFile(ctx, extracted, title = extracted.name)
                                },
                                onToast = ::toast
                            )
                            FileKind.APK -> ApkViewerBody(
                                rf = rfNow,
                                topPad = contentTopPad,
                                query = searchQuery,
                                accent = style.accent,
                                onMatchCount = { findActiveIdx = 0; findTotalCount = it },
                                onInstall = { installApk(rfNow) },
                                onBrowseContents = { },
                                onCopy = ::copyToClipboard
                            )
                            else -> GenericFileBody(
                                rf = rfNow,
                                topPad = contentTopPad,
                                accent = style.accent,
                                onSaveCopy = {
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) {
                                            FileViewerEngine.saveCopyToDownloads(ctx, rfNow.localFile, rfNow.displayName, rfNow.mime)
                                        }
                                        Haptics.fire(view, if (ok) Hx.SUCCESS else Hx.ERROR)
                                        toast(if (ok) "Saved to Downloads/AurexBrowser" else "Could not save copy")
                                    }
                                },
                                onShare = { shareCurrentFile(rfNow) },
                                onOpenExternal = { openExternal(rfNow) }
                            )
                        }
                    }
                }
            }
        }

        // Layer 2: Floating Liquid Glass Header + Search Bar + Popovers + Toast
        Box(Modifier.fillMaxSize()) {
            if (!isScrollCapturing) {
                val hdrBase = viewerBg
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(104.dp)
                        .background(
                            Brush.verticalGradient(
                                0f to hdrBase,
                                0.78f to hdrBase.copy(alpha = 0.98f),
                                1f to Color.Transparent
                            )
                        )
                )
            }
            Column(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached) {
                            scrollBridge?.topChromePx = coords.boundsInWindow().bottom.roundToInt()
                        }
                    }
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.liquidGlass(CircleShape, 1.02f, 0f, reactive = false)) {
                        GlassIconButton(
                            AppleIcons.ArrowBack, "Back",
                            onClick = onClose,
                            size = 44.dp, iconSize = 20.dp, filled = false
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            rfNow?.displayName ?: "Aurex Viewer",
                            color = TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.2).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val sub = if (rfNow != null) {
                            listOfNotNull(rfNow.kind.label, formatBytes(rfNow.sizeBytes), headerMeta).joinToString(" · ")
                        } else "Universal File Viewer"
                        Text(
                            sub,
                            color = TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (rfNow != null) {
                        Spacer(Modifier.width(8.dp))
                        Row(
                            Modifier
                                .liquidGlass(Capsule, 1.02f, 0f, reactive = false)
                                .padding(horizontal = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (supportsPresent) {
                                GlassIconButton(
                                    AppleIcons.Present, "Present",
                                    onClick = {
                                        if (rfNow.kind != FileKind.PPTX && rfNow.kind != FileKind.PDF) presentStartPage = 0
                                        showMenu = false
                                        searchOpen = false
                                        presenting = true
                                    },
                                    size = 40.dp, iconSize = 19.dp,
                                    tint = style.accent,
                                    filled = false
                                )
                            }
                            GlassIconButton(
                                AppleIcons.MoreVert, "More options",
                                onClick = { showMenu = !showMenu },
                                size = 40.dp, iconSize = 19.dp, filled = false
                            )
                        }
                    }
                }

            }

            // More Actions Floating Popover
            LiquidFloatingWindow(
                visible = showMenu && rfNow != null,
                onDismiss = { showMenu = false },
                fromTop = true,
                anchorOffset = 66.dp
            ) {
                val f = rfNow
                if (f != null) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (supportsZoomText) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("Text size", color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                                Row(
                                    Modifier
                                        .height(34.dp)
                                        .clip(Capsule)
                                        .background(TextPrimary.copy(alpha = if (dark) 0.10f else 0.07f), Capsule)
                                        .border(0.75.dp, Separator, Capsule),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    GlowPress(
                                        onClick = { fontScale = (fontScale - 0.10f).coerceIn(0.75f, 1.85f) },
                                        enabled = fontScale > 0.76f,
                                        shape = Capsule
                                    ) {
                                        Box(Modifier.width(40.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                            Text("A−", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                                        }
                                    }
                                    Box(Modifier.width(0.75.dp).height(16.dp).background(Separator))
                                    GlowPress(
                                        onClick = { fontScale = 1f },
                                        shape = Capsule
                                    ) {
                                        Box(Modifier.widthIn(min = 46.dp).fillMaxHeight().padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                                            Text(
                                                "${(fontScale * 100).toInt()}%",
                                                color = if (fontScale != 1f) style.accent else TextPrimary,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                    Box(Modifier.width(0.75.dp).height(16.dp).background(Separator))
                                    GlowPress(
                                        onClick = { fontScale = (fontScale + 0.10f).coerceIn(0.75f, 1.85f) },
                                        enabled = fontScale < 1.84f,
                                        shape = Capsule
                                    ) {
                                        Box(Modifier.width(40.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                            Text("A+", color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                                        }
                                    }
                                }
                            }
                            Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).height(0.5.dp).background(Separator))
                        }
                        if (supportsSearch) {
                            ViewerMenuRow(
                                AppleIcons.Search,
                                if (effectiveKind == FileKind.PDF) "Go to page" else "Find in file",
                                style.accent
                            ) {
                                showMenu = false
                                searchOpen = true
                            }
                        }
                        if (effectiveKind == FileKind.PDF) {
                            ViewerMenuRow(
                                icon = AppleIcons.DarkMode,
                                label = "Invert colors",
                                tint = if (pdfInvertNight) style.accent else TextPrimary,
                                value = if (pdfInvertNight) "On" else "Off",
                                active = pdfInvertNight
                            ) {
                                pdfInvertNight = !pdfInvertNight
                                showMenu = false
                                toast(if (pdfInvertNight) "PDF Night mode on" else "PDF Night mode off")
                            }
                        }
                        if (effectiveKind == FileKind.PPTX && pptxCurrentHasNotes) {
                            ViewerMenuRow(
                                icon = AppleIcons.Doc,
                                label = "Speaker notes",
                                tint = if (pptxNotesOpen) style.accent else TextPrimary,
                                value = if (pptxNotesOpen) "On" else "Off",
                                active = pptxNotesOpen
                            ) {
                                pptxNotesOpen = !pptxNotesOpen
                                showMenu = false
                            }
                        }
                        ViewerMenuRow(AppleIcons.Share, "Share file", TextPrimary) {
                            showMenu = false
                            shareCurrentFile(f)
                        }
                        ViewerMenuRow(AppleIcons.Download, "Save copy to Downloads", TextPrimary) {
                            showMenu = false
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    FileViewerEngine.saveCopyToDownloads(ctx, f.localFile, f.displayName, f.mime)
                                }
                                Haptics.fire(view, if (ok) Hx.SUCCESS else Hx.ERROR)
                                toast(if (ok) "Saved to Downloads/AurexBrowser" else "Could not save copy")
                            }
                        }
                        ViewerMenuRow(AppleIcons.OpenInBrowser, "Open with another app", TextPrimary) {
                            showMenu = false
                            openExternal(f)
                        }
                    }
                }
            }

            // Bottom Floating Liquid Glass Find Sheet (rides cleanly above keyboard & nav bar!)
            if (searchOpen && supportsSearch && !isScrollCapturing) {
                val isPdfFind = effectiveKind == FileKind.PDF
                val ph = when {
                    isPdfFind && pdfTotalPages > 0 -> "Go to page (1–$pdfTotalPages)…"
                    isPdfFind -> "Go to page number…"
                    else -> "Find in file…"
                }
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .comfortableNavOrImePadding()
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    UnifiedFindBar(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        current = if (findTotalCount > 0) (findActiveIdx + 1).coerceIn(1, findTotalCount) else 0,
                        total = findTotalCount,
                        onPrev = { findStepDir = -1; findStepSeq++ },
                        onNext = { findStepDir = 1; findStepSeq++ },
                        onClose = { searchOpen = false; searchQuery = "" },
                        placeholder = ph,
                        numericOnly = isPdfFind
                    )
                }
            }

            // Fullscreen Zoom Lightbox for embedded DOC/DOCX & PPT/PPTX images
            val lbBmp = zoomLightboxBmp
            if (lbBmp != null && !lbBmp.isRecycled) {
                EmbeddedImageLightbox(bitmap = lbBmp, accent = style.accent, onDismiss = { zoomLightboxBmp = null })
            }

            // Floating Toast Pill — clears PDF/Image/Code/EPUB bottom bars & Bottom Find Sheet (0 overlap!)
            val hasFloatingBottomPill = effectiveKind in setOf(
                FileKind.IMAGE, FileKind.CODE, FileKind.TEXT, FileKind.EPUB
            )
            val toastBottomPad = when {
                searchOpen && supportsSearch -> 82.dp
                hasFloatingBottomPill -> 82.dp
                else -> 26.dp
            }
            AnimatedVisibility(
                visible = toastMsg != null && !isScrollCapturing,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .then(if (searchOpen && supportsSearch) Modifier.comfortableNavOrImePadding() else Modifier.comfortableNavBarsPadding())
                    .padding(bottom = toastBottomPad, start = 24.dp, end = 24.dp),
                enter = fadeIn(tween(130)) + slideInVertically { it / 2 } + scaleIn(initialScale = 0.92f),
                exit = fadeOut(tween(100)) + slideOutVertically { it / 2 } + scaleOut(targetScale = 0.94f)
            ) {
                Row(
                    Modifier
                        .liquidGlass(Capsule, 1.12f, reactive = false)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(7.dp).background(style.accent, CircleShape))
                    Spacer(Modifier.width(9.dp))
                    Text(toastMsg.orEmpty(), color = TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun ViewerMenuRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    value: String? = null,
    active: Boolean = false,
    onClick: () -> Unit
) {
    val style = LocalGlassStyle.current
    val dark = LocalPalette.current.dark
    GlowPress(onClick = onClick, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(12.dp))
            Text(
                label,
                color = TextPrimary,
                fontSize = 14.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (value != null) {
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(Capsule)
                        .background(
                            if (active) style.accent else (if (dark) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.08f)),
                            Capsule
                        )
                        .padding(horizontal = 8.dp, vertical = 2.5.dp)
                ) {
                    Text(
                        value,
                        color = if (active) Color.White else TextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * Blink-free delayed loading indicator:
 *  - Shows nothing for the first 320ms so fast local opens (< 250ms) NEVER flash "Loading…"!
 *  - Fades in gently only if a very large or remote file genuinely takes longer.
 */
@Composable
private fun ViewerDelayedLoadingHint(
    label: String,
    topPad: androidx.compose.ui.unit.Dp,
    surfaceColor: Color? = null
) {
    var visible by remember(label) { mutableStateOf(false) }
    LaunchedEffect(label) {
        delay(320L)
        visible = true
    }
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(180),
        label = "delayedLoadAlpha"
    )
    Box(
        Modifier
            .fillMaxSize()
            .then(if (surfaceColor != null) Modifier.background(surfaceColor) else Modifier)
            .padding(top = topPad),
        contentAlignment = Alignment.Center
    ) {
        if (alpha > 0.01f) {
            Text(
                label,
                color = TextSecondary.copy(alpha = alpha),
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

/**
 * Smooth 115ms Apple-style fade-in for freshly parsed content (0ms / instant when already cached!).
 */
@Composable
private fun ViewerSmoothReveal(
    key: Any,
    skipAnim: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val reveal = remember(key) { androidx.compose.animation.core.Animatable(if (skipAnim || PerfTier.low) 1f else 0f) }
    LaunchedEffect(key, skipAnim) {
        if (reveal.value < 0.999f) {
            reveal.animateTo(1f, tween(115, easing = AurexMotion.EaseApple))
        }
    }
    Box(
        modifier = modifier.graphicsLayer { alpha = reveal.value },
        content = content
    )
}

@Composable
private fun ViewerInfoRow(label: String, value: String, onCopy: (() -> Unit)? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(TextPrimary.copy(alpha = 0.06f), RoundedCornerShape(12.dp))
            .then(if (onCopy != null) Modifier.clickableHaptic(onClick = onCopy) else Modifier)
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            if (onCopy != null) Text("Tap to copy", color = LocalGlassStyle.current.accent, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(2.dp))
        Text(value, color = TextPrimary, fontSize = 12.5.sp, lineHeight = 17.sp)
    }
}

// ── 1. Native PDF Viewer (PdfRenderer + Pinch Zoom + Night Invert + Jump-to-Page) ──

@Composable
private fun PdfViewerBody(
    rf: ResolvedFile,
    topPad: androidx.compose.ui.unit.Dp,
    initialPage: Int = 0,
    pageJumpQuery: String,
    invertNight: Boolean = false,
    onPageCountKnown: (Int) -> Unit,
    onCurrentPageChanged: (Int) -> Unit
) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialPage.coerceAtLeast(0))
    var pageCount by remember(rf.localFile.absolutePath) { mutableIntStateOf(0) }
    var pdfError by remember(rf.localFile.absolutePath) { mutableStateOf<String?>(null) }
    val zoomState = rememberViewerZoomState(rf.localFile.absolutePath, maxZoom = 5f)
    val scrollBridge = LocalViewerScrollBridge.current
    RegisterLazyListForScrollCapture(listState, isPdf = true)

    val pdfMutex = remember { Mutex() }
    var pfdHolder by remember(rf.localFile.absolutePath) { mutableStateOf<ParcelFileDescriptor?>(null) }
    var rendererHolder by remember(rf.localFile.absolutePath) { mutableStateOf<PdfRenderer?>(null) }

    DisposableEffect(rf.localFile.absolutePath) {
        val opened = runCatching {
            val pfd = ParcelFileDescriptor.open(rf.localFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val r = PdfRenderer(pfd)
            pfd to r
        }.onFailure {
            pdfError = "This PDF may be password-protected or corrupted."
        }.getOrNull()
        if (opened != null) {
            pfdHolder = opened.first
            rendererHolder = opened.second
            pageCount = opened.second.pageCount
            onPageCountKnown(opened.second.pageCount)
        }
        onDispose {
            runCatching { rendererHolder?.close() }
            runCatching { pfdHolder?.close() }
            rendererHolder = null
            pfdHolder = null
        }
    }

    val invertFilter = remember {
        ColorFilter.colorMatrix(
            androidx.compose.ui.graphics.ColorMatrix(
                floatArrayOf(
                    -1f, 0f, 0f, 0f, 255f,
                    0f, -1f, 0f, 0f, 255f,
                    0f, 0f, -1f, 0f, 255f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    LaunchedEffect(pageJumpQuery, pageCount) {
        val target = pageJumpQuery.toIntOrNull()
        if (target != null && pageCount > 0 && target in 1..pageCount) {
            listState.animateScrollToItem(target - 1)
        }
    }

    if (pdfError != null) {
        Box(Modifier.fillMaxSize().padding(top = topPad), contentAlignment = Alignment.Center) {
            EmptyState(AppleIcons.Doc, "Cannot render PDF", pdfError.orEmpty())
        }
        return
    }

    if (pageCount > 0) {
        val curPage = (listState.firstVisibleItemIndex + 1).coerceIn(1, pageCount)
        LaunchedEffect(curPage) { onCurrentPageChanged(curPage - 1) }
    }

    Box(Modifier.fillMaxSize()) {
        ViewerZoomBox(
            state = zoomState,
            doubleTapZoom = 2.25f,
            pillBottomPadding = 18.dp
        ) {
            LazyColumn(
                state = listState,
                userScrollEnabled = !zoomState.isZoomed,
                contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = topPad, bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
            items(pageCount, key = { it }) { pageIdx ->
                var pageBmp by remember(rf.localFile.absolutePath, pageIdx) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(rf.localFile.absolutePath, pageIdx, rendererHolder) {
                    val r = rendererHolder ?: return@LaunchedEffect
                    val bmp = withContext(Dispatchers.IO) {
                        pdfMutex.withLock {
                            runCatching {
                                r.openPage(pageIdx).use { page ->
                                    val targetW = if (PerfTier.low) 840 else 1280
                                    val ratio = targetW.toFloat() / page.width.coerceAtLeast(1).toFloat()
                                    val targetH = (page.height * ratio).toInt().coerceIn(200, 2600)
                                    Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888).also { out ->
                                        out.eraseColor(android.graphics.Color.WHITE)
                                        page.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    }
                                }
                            }.getOrNull()
                        }
                    }
                    pageBmp = bmp
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RectangleShape)
                        .background(if (invertNight) Color(0xFF14161D) else Color.White)
                        .border(0.75.dp, if (LocalPalette.current.dark) Color.White.copy(alpha = 0.14f) else Color(0xFF0F172A).copy(alpha = 0.10f), RectangleShape),
                    contentAlignment = Alignment.Center
                ) {
                    val b = pageBmp
                    if (b != null && !b.isRecycled) {
                        Image(
                            bitmap = b.asImageBitmap(),
                            contentDescription = "Page ${pageIdx + 1}",
                            contentScale = ContentScale.FillWidth,
                            colorFilter = if (invertNight) invertFilter else null,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Box(Modifier.fillMaxWidth().height(380.dp))
                    }
                    if (scrollBridge?.capturingScrollShot != true) {
                        Text(
                            "${pageIdx + 1} / $pageCount",
                            color = Color.White,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(8.dp)
                                .clip(Capsule)
                                .background(Color.Black.copy(alpha = 0.58f), Capsule)
                                .padding(horizontal = 8.dp, vertical = 2.5.dp)
                        )
                    }
                }
            }
        }

        }
    }
}

// ── 2. Image & Animated GIF/WebP Viewer (Zoom 1x-6x, Pan, Rotate, Wallpaper) ──

@Composable
private fun ImageViewerBody(
    rf: ResolvedFile,
    topPad: androidx.compose.ui.unit.Dp,
    accent: Color,
    onToast: (String) -> Unit,
    onShare: () -> Unit,
    onSetWallpaper: (Bitmap) -> Unit
) {
    val ctx = LocalContext.current
    var bmp by remember(rf.localFile.absolutePath) { mutableStateOf<Bitmap?>(null) }
    var meta by remember(rf.localFile.absolutePath) { mutableStateOf<ImageMeta?>(null) }
    val zoomState = rememberViewerZoomState(rf.localFile.absolutePath, maxZoom = 6f)
    var rotation by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(rf.localFile.absolutePath) {
        val m = withContext(Dispatchers.IO) { FileViewerEngine.inspectImage(rf.localFile, rf.ext) }
        meta = m
        bmp = withContext(Dispatchers.IO) { FileViewerEngine.decodeImageBounded(rf.localFile, if (PerfTier.low) 1600 else 2400) }
    }

    Box(Modifier.fillMaxSize()) {
        ViewerZoomBox(
            state = zoomState,
            doubleTapZoom = 2.6f,
            showResetPill = false,
            extraRotationDeg = rotation,
            modifier = Modifier.fillMaxSize().padding(top = topPad, bottom = 78.dp)
        ) {
            val m = meta
            if (m != null && m.isAnimated && Build.VERSION.SDK_INT >= 28) {
                AndroidView(
                    factory = { c ->
                        ImageView(c).apply {
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            runCatching {
                                val src = ImageDecoder.createSource(rf.localFile)
                                val dr = ImageDecoder.decodeDrawable(src)
                                setImageDrawable(dr)
                                (dr as? AnimatedImageDrawable)?.start()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                val b = bmp
                if (b != null && !b.isRecycled) {
                    Image(
                        bitmap = b.asImageBitmap(),
                        contentDescription = rf.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    ViewerDelayedLoadingHint("Decoding image…", topPad = 0.dp)
                }
            }
        }

        // Bottom Floating Image Tools Bar
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .comfortableNavBarsPadding()
                .padding(bottom = 16.dp, start = 16.dp, end = 16.dp)
                .liquidGlass(Capsule, 1.15f, 0.04f, reactive = false)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            meta?.takeIf { it.width > 0 && it.height > 0 }?.let { im ->
                Text(
                    "${im.width}×${im.height} · ${im.formatLabel}",
                    color = TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 6.dp, end = 4.dp)
                )
                Box(Modifier.width(1.dp).height(16.dp).background(Separator))
            }
            GlassIconButton(
                AppleIcons.RotateRight, "Rotate 90°",
                onClick = { rotation = (rotation + 90f) % 360f },
                size = 36.dp, iconSize = 18.dp, filled = false
            )
            if (zoomState.isZoomed) {
                GlassIconButton(
                    AppleIcons.FitScreen, "Reset zoom",
                    onClick = { zoomState.reset() },
                    tint = accent, size = 36.dp, iconSize = 18.dp, filled = false
                )
            }
            bmp?.let { b ->
                GlassIconButton(
                    AppleIcons.Palette, "Set as Start wallpaper",
                    onClick = { onSetWallpaper(b) },
                    tint = accent, size = 36.dp, iconSize = 18.dp, filled = false
                )
            }
            GlassIconButton(
                AppleIcons.Download, "Save copy",
                onClick = {
                    val ok = FileViewerEngine.saveCopyToDownloads(ctx, rf.localFile, rf.displayName, rf.mime)
                    onToast(if (ok) "Saved to Downloads/AurexBrowser" else "Save failed")
                },
                size = 36.dp, iconSize = 18.dp, filled = false
            )
            GlassIconButton(
                AppleIcons.Share, "Share image",
                onClick = onShare,
                size = 36.dp, iconSize = 18.dp, filled = false
            )
        }
    }
}

// ── 3. Offline Sandboxed HTML / SVG / Markdown Previewer ─────────────────────

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun HtmlWebViewerBody(
    html: String,
    topPad: androidx.compose.ui.unit.Dp,
    dark: Boolean,
    textZoomPct: Int = 100,
    query: String = "",
    findStepSeq: Int = 0,
    findStepDir: Int = 1,
    onFindResult: ((Int, Int) -> Unit)? = null
) {
    val bgInt = if (dark) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt()
    // Strip any untrusted `<script>` blocks so we can safely run Aurex's own WebGlowFind engine offline!
    val safeHtml = remember(html) {
        html.replace(HTML_VIEW_SCRIPT_RE, "")
            .replace(HTML_VIEW_EVENT_RE, "")
            .replace(HTML_VIEW_NOSCALE_RE, "user-scalable=yes")
            .replace(HTML_VIEW_MAXSCALE_RE, "maximum-scale=6")
    }
    var webRef by remember { mutableStateOf<WebView?>(null) }
    RegisterWebViewForScrollCapture(webRef)
    var lastQueried by remember { mutableStateOf("") }

    LaunchedEffect(webRef, query, safeHtml, dark) {
        val wv = webRef ?: return@LaunchedEffect
        if (query.isBlank()) {
            if (lastQueried.isNotEmpty()) {
                lastQueried = ""
                WebGlowFind.clear(wv)
                onFindResult?.invoke(0, 0)
            }
        } else {
            lastQueried = query
            delay(85L)
            WebGlowFind.find(wv, query, dark) { cur1, tot ->
                onFindResult?.invoke((cur1 - 1).coerceAtLeast(0), tot)
            }
        }
    }
    LaunchedEffect(findStepSeq) {
        if (findStepSeq > 0 && query.isNotBlank()) {
            WebGlowFind.step(webRef, findStepDir >= 0) { cur1, tot ->
                onFindResult?.invoke((cur1 - 1).coerceAtLeast(0), tot)
            }
        }
    }

    AndroidView(
        factory = { c ->
            WebView(c).apply {
                setBackgroundColor(bgInt)
                settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    blockNetworkLoads = true
                    builtInZoomControls = true
                    displayZoomControls = false
                    setSupportZoom(true)
                    textZoom = textZoomPct
                }
                setFindListener { activeOrdinal, numMatches, _ ->
                    onFindResult?.invoke(activeOrdinal, numMatches)
                }
                tag = safeHtml
                loadDataWithBaseURL(null, safeHtml, "text/html", "utf-8", null)
                webRef = this
            }
        },
        update = { wv ->
            webRef = wv
            wv.setBackgroundColor(bgInt)
            if (wv.settings.textZoom != textZoomPct) wv.settings.textZoom = textZoomPct
            if (wv.tag != safeHtml) {
                wv.tag = safeHtml
                wv.loadDataWithBaseURL(null, safeHtml, "text/html", "utf-8", null)
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topPad)
    )
}

@Composable
private fun RichWebOrSourceBody(
    rf: ResolvedFile,
    topPad: androidx.compose.ui.unit.Dp,
    dark: Boolean,
    query: String,
    findStepSeq: Int,
    findStepDir: Int,
    hideBottomBar: Boolean = false,
    fontScale: Float,
    accent: Color,
    onFindResult: (Int, Int) -> Unit,
    onCopy: (String, String) -> Unit,
    onToast: (String) -> Unit
) {
    var tabMode by remember(rf.localFile.absolutePath) { mutableIntStateOf(0) } // 0 = Preview, 1 = Source
    var rawText by remember(rf.localFile.absolutePath) { mutableStateOf<String?>(null) }
    LaunchedEffect(rf.localFile.absolutePath) {
        rawText = withContext(Dispatchers.IO) { FileViewerEngine.readTextBounded(rf.localFile) }
    }
    val content = rawText
    if (content == null) {
        ViewerDelayedLoadingHint("Loading document…", topPad)
        return
    }
    val accentHex = remember(accent) { String.format("#%06X", 0xFFFFFF and accent.toArgb()) }
    val renderedHtml = remember(content, dark, accentHex, rf.kind) {
        if (rf.kind == FileKind.MARKDOWN) FileViewerEngine.markdownToHtml(content, dark, accentHex) else content
    }

    Column(Modifier.fillMaxSize().padding(top = topPad)) {
        GlassSegmented(
            options = listOf("Preview", "Source"),
            selected = tabMode,
            onSelect = { tabMode = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
        )
        if (tabMode == 0) {
            HtmlWebViewerBody(
                html = renderedHtml,
                topPad = 6.dp,
                dark = dark,
                textZoomPct = (fontScale * 100).toInt().coerceIn(70, 200),
                query = query,
                findStepSeq = findStepSeq,
                findStepDir = findStepDir,
                onFindResult = onFindResult
            )
        } else {
            TextCodeViewerBody(
                rf = rf,
                topPad = 6.dp,
                dark = dark,
                query = query,
                findStepSeq = findStepSeq,
                findStepDir = findStepDir,
                hideBottomBar = hideBottomBar,
                fontScale = fontScale,
                accent = accent,
                onFindResult = onFindResult,
                onCopy = onCopy,
                onToast = onToast
            )
        }
    }
}

// ── 4. Code, Text, JSON, XML, Logs & Editor (Syntax Highlight + JSON Format + Edit/Save) ──

@Composable
private fun TextCodeViewerBody(
    rf: ResolvedFile,
    topPad: androidx.compose.ui.unit.Dp,
    dark: Boolean,
    query: String,
    findStepSeq: Int,
    findStepDir: Int,
    hideBottomBar: Boolean = false,
    fontScale: Float,
    accent: Color,
    onFindResult: (Int, Int) -> Unit,
    onCopy: (String, String) -> Unit,
    onToast: (String) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var rawText by remember(rf.localFile.absolutePath) { mutableStateOf<String?>(null) }
    var editing by remember(rf.localFile.absolutePath) { mutableStateOf(false) }
    var draftText by remember(rf.localFile.absolutePath) { mutableStateOf("") }
    var wordWrap by remember { mutableStateOf(rf.kind == FileKind.TEXT) }
    var lineNumbers by remember { mutableStateOf(rf.kind == FileKind.CODE) }
    var jsonPretty by remember { mutableStateOf(false) }

    val saveDocLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { outUri ->
        if (outUri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        ctx.contentResolver.openOutputStream(outUri)?.use { os ->
                            os.write(draftText.toByteArray(Charsets.UTF_8))
                        }
                        true
                    }.getOrDefault(false)
                }
                onToast(if (ok) "Saved edited copy" else "Could not save file")
            }
        }
    }

    LaunchedEffect(rf.localFile.absolutePath) {
        val loaded = withContext(Dispatchers.IO) { FileViewerEngine.readTextBounded(rf.localFile) }
        rawText = loaded
        draftText = loaded
    }

    val loaded = rawText
    if (loaded == null) {
        ViewerDelayedLoadingHint("Reading text…", topPad, if (dark) Color(0xFF10141F) else Color.White)
        return
    }

    val isJson = rf.ext == "json" || rf.ext == "jsonc" || loaded.trimStart().let { it.startsWith("{") || it.startsWith("[") }
    val displayText = remember(loaded, jsonPretty) {
        if (isJson && jsonPretty) FileViewerEngine.formatJson(loaded, true) ?: loaded else loaded
    }
    val matchOffsets = remember(displayText, query) {
        if (query.isEmpty()) emptyList()
        else {
            val out = ArrayList<Int>()
            var pos = 0
            while (out.size < 500) {
                val idx = displayText.indexOf(query, pos, ignoreCase = true)
                if (idx < 0) break
                out.add(idx)
                pos = idx + query.length
            }
            out
        }
    }
    val matchCount = matchOffsets.size
    var activeMatch by remember(displayText, query) { mutableIntStateOf(0) }
    LaunchedEffect(matchCount, activeMatch, query) {
        if (query.isEmpty() || matchCount == 0) onFindResult(0, 0)
        else onFindResult(activeMatch.coerceIn(0, matchCount - 1), matchCount)
    }
    LaunchedEffect(findStepSeq) {
        if (findStepSeq > 0 && matchCount > 0) {
            activeMatch = ((activeMatch + (if (findStepDir >= 0) 1 else -1)) % matchCount + matchCount) % matchCount
        }
    }

    val scrollBridge = LocalViewerScrollBridge.current
    val zoomState = rememberViewerZoomState(rf.localFile.absolutePath, maxZoom = 4.5f)
    Box(Modifier.fillMaxSize()) {
        if (editing) {
            val editScroll = rememberScrollState()
            RegisterScrollStateForScrollCapture(editScroll)
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(top = topPad, start = 6.dp, end = 6.dp, bottom = 78.dp)
                    .imePadding()
                    .groupedSurface(RoundedCornerShape(18.dp), reactive = false)
                    .padding(12.dp)
            ) {
                BasicTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    textStyle = TextStyle(
                        color = TextPrimary,
                        fontSize = (13.5f * fontScale).sp,
                        fontFamily = if (rf.kind == FileKind.CODE) FontFamily.Monospace else FontFamily.Default,
                        lineHeight = (20f * fontScale).sp
                    ),
                    cursorBrush = SolidColor(accent),
                    modifier = Modifier.fillMaxSize().verticalScroll(editScroll)
                )
            }
        } else {
            val lines = remember(displayText) { displayText.lines() }
            val lineChunks = remember(lines) { lines.chunked(40) }
            val horizScroll = rememberScrollState()
            val listState = rememberLazyListState()
            RegisterLazyListForScrollCapture(listState)
            val mono = rf.kind == FileKind.CODE || rf.ext == "log" || rf.ext == "json"
            val fontSizeSp = (13.5f * fontScale).sp
            val lineHeightSp = (20f * fontScale).sp

            LaunchedEffect(activeMatch, matchOffsets) {
                val off = matchOffsets.getOrNull(activeMatch) ?: return@LaunchedEffect
                var ln = 0
                for (k in 0 until off.coerceAtMost(displayText.length)) {
                    if (displayText[k] == '\n') ln++
                }
                val chunkIdx = (ln / 40).coerceIn(0, (lineChunks.size - 1).coerceAtLeast(0))
                listState.animateScrollToItem(chunkIdx)
            }

            ViewerZoomBox(
                state = zoomState,
                doubleTapZoom = 2.0f,
                pillBottomPadding = 72.dp
            ) {
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        userScrollEnabled = !zoomState.isZoomed,
                        contentPadding = PaddingValues(start = 0.dp, end = 0.dp, top = topPad, bottom = 92.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                        modifier = Modifier.fillMaxSize().background(if (dark) Color(0xFF10141F) else Color.White)
                    ) {
                    itemsIndexed(lineChunks, key = { idx, _ -> idx }) { cIdx, chunk ->
                        val chunkTxt = remember(chunk) { chunk.joinToString("\n") }
                        val chunkStartMatch = remember(displayText, query, cIdx, lineChunks) {
                            if (query.isEmpty()) 0
                            else {
                                var prevHits = 0
                                for (p in 0 until cIdx) {
                                    val t = lineChunks[p].joinToString("\n")
                                    var pos = 0
                                    while (true) {
                                        val ix = t.indexOf(query, pos, ignoreCase = true)
                                        if (ix < 0) break
                                        prevHits++
                                        pos = ix + query.length
                                    }
                                }
                                prevHits
                            }
                        }
                        val localActive = if (query.isEmpty() || matchCount == 0) -1 else (activeMatch - chunkStartMatch)
                        val hl = remember(chunkTxt, dark, mono, rf.ext) {
                            FileViewerEngine.highlightCode(chunkTxt, if (mono) rf.ext else "", dark, query = "", activeMatchIndex = -1)
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .then(if (!wordWrap) Modifier.horizontalScroll(horizScroll) else Modifier)
                                .padding(
                                    start = 14.dp,
                                    end = 14.dp,
                                    top = if (cIdx == 0) 6.dp else 1.dp,
                                    bottom = if (cIdx == lineChunks.lastIndex) 12.dp else 1.dp
                                )
                        ) {
                            if (lineNumbers) {
                                val startLine = cIdx * 40 + 1
                                val nums = remember(startLine, chunk.size) {
                                    (startLine until startLine + chunk.size).joinToString("\n")
                                }
                                Text(
                                    nums,
                                    color = TextTertiary,
                                    fontSize = fontSizeSp,
                                    lineHeight = lineHeightSp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(end = 12.dp)
                                )
                            }
                            GlowingFindText(
                                text = hl,
                                query = query,
                                activeLocalIndex = localActive,
                                dark = dark,
                                style = TextStyle(
                                    color = TextPrimary,
                                    fontSize = fontSizeSp,
                                    lineHeight = lineHeightSp,
                                    fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default
                                ),
                                softWrap = wordWrap
                            )
                        }
                    }
                }
            }
            }
        }

        // Floating Bottom Toolbar for Text/Code (hidden cleanly during Find or Scroll Screenshot!)
        if (!hideBottomBar && scrollBridge?.capturingScrollShot != true) {
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .comfortableNavBarsPadding()
                .padding(bottom = 14.dp, start = 16.dp, end = 16.dp)
                .liquidGlass(Capsule, 1.15f, 0.04f, reactive = false)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (editing) {
                GlassPillButton("Save copy", icon = AppleIcons.Check, accent = true, onClick = {
                    saveDocLauncher.launch(rf.displayName)
                })
                GlassPillButton("Done", onClick = { editing = false; rawText = draftText })
            } else {
                ViewerMiniChip(if (wordWrap) "Wrap: On" else "Wrap: Off", active = wordWrap, accent = accent) { wordWrap = !wordWrap }
                ViewerMiniChip(if (lineNumbers) "# Lines" else "No #", active = lineNumbers, accent = accent) { lineNumbers = !lineNumbers }
                if (isJson) {
                    ViewerMiniChip(if (jsonPretty) "Raw" else "Pretty JSON", active = jsonPretty, accent = accent) { jsonPretty = !jsonPretty }
                }
                if (loaded.length <= 250_000) {
                    ViewerMiniChip("Edit", active = false, accent = accent) { draftText = displayText; editing = true }
                }
            }
        }
        }
    }
}

@Composable
private fun ViewerMiniChip(label: String, active: Boolean, accent: Color, onClick: () -> Unit) {
    GlowPress(
        onClick = onClick,
        shape = Capsule,
        modifier = Modifier
            .clip(Capsule)
            .background(if (active) accent.copy(alpha = 0.20f) else TextPrimary.copy(alpha = 0.07f), Capsule)
            .border(0.75.dp, if (active) accent.copy(alpha = 0.45f) else Separator, Capsule)
    ) {
        Text(
            label,
            color = if (active) accent else TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
        )
    }
}

// ── 5. Shared High-Fidelity Office Typography Engine & Word Viewer (DOCX / DOC / ODT / RTF) ──

private fun resolveDocFontFamily(code: Int): FontFamily = when (code) {
    RichOfficeParser.FONT_SERIF -> FontFamily.Serif
    RichOfficeParser.FONT_MONO -> FontFamily.Monospace
    RichOfficeParser.FONT_CURSIVE -> FontFamily.Cursive
    else -> FontFamily.SansSerif
}

private fun adaptOfficeColor(argb: Int?, defaultInk: Color, dark: Boolean): Color {
    if (argb == null) return defaultInk
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    val luma = 0.299f * r + 0.587f * g + 0.114f * b
    val sat = maxOf(r, g, b) - minOf(r, g, b)
    return when {
        dark && luma < 72f && sat < 45 -> defaultInk
        dark && luma < 95f && sat >= 45 -> Color(
            (r + 95).coerceAtMost(255),
            (g + 95).coerceAtMost(255),
            (b + 95).coerceAtMost(255)
        )
        !dark && luma > 215f && sat < 45 -> defaultInk
        else -> Color(argb)
    }
}

private fun adaptOfficeFillColor(argb: Int?, dark: Boolean): Color? {
    if (argb == null) return null
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    val luma = 0.299f * r + 0.587f * g + 0.114f * b
    val sat = maxOf(r, g, b) - minOf(r, g, b)
    // Pure/near-white shading (e.g. Word's default FFFFFF cell fill) is paper background, never a dark-mode whitish wash!
    if (luma > 238f && sat < 14) return null
    if (dark && luma < 16f && sat < 12) return null
    // Neutral light-gray shading in dark mode -> clean subtle dark-surface tint instead of bright white glare
    if (dark && sat < 18 && luma >= 175f) {
        return Color.White.copy(alpha = 0.08f)
    }
    val alpha = if (dark) 0.22f else 0.30f
    return Color(r, g, b).copy(alpha = alpha)
}

private fun buildRichDocAnnotatedString(
    spans: List<DocSpan>,
    fallbackText: String,
    baseSp: Float,
    defaultBold: Boolean,
    defaultInk: Color,
    fontScale: Float,
    dark: Boolean
): AnnotatedString = buildAnnotatedString {
    if (spans.isEmpty()) {
        append(fallbackText)
        if (defaultBold) {
            addStyle(SpanStyle(fontWeight = FontWeight.ExtraBold, color = if (dark) Color.White else Color(0xFF060912)), 0, length)
        }
        return@buildAnnotatedString
    }
    for (sp in spans) {
        val rawChunk = if (sp.allCaps) sp.text.uppercase(Locale.US) else sp.text
        val sStart = length
        append(rawChunk)
        val sEnd = length
        val deco = when {
            sp.underline && sp.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
            sp.underline -> TextDecoration.Underline
            sp.strike -> TextDecoration.LineThrough
            else -> TextDecoration.None
        }
        val rawSp = sp.fontSizeSp ?: baseSp
        val effSp = when (sp.vertAlign) {
            1, -1 -> (rawSp * 0.74f).coerceAtLeast(9.5f)
            else -> rawSp
        }
        val baseShift = when (sp.vertAlign) {
            1 -> BaselineShift.Superscript
            -1 -> BaselineShift.Subscript
            else -> null
        }
        val isBold = sp.bold || defaultBold
        val boldInk = if (dark) Color.White else Color(0xFF060912)
        val runColor = if (sp.colorArgb != null) adaptOfficeColor(sp.colorArgb, if (isBold) boldInk else defaultInk, dark)
        else if (isBold) boldInk else defaultInk
        addStyle(
            SpanStyle(
                fontWeight = if (isBold) FontWeight.ExtraBold else FontWeight.Normal,
                fontStyle = if (sp.italic) FontStyle.Italic else FontStyle.Normal,
                textDecoration = deco,
                fontSize = (effSp * fontScale).sp,
                color = runColor,
                background = sp.highlightArgb?.let { Color(it).copy(alpha = if (dark) 0.34f else 0.42f) } ?: Color.Unspecified,
                fontFamily = resolveDocFontFamily(sp.fontFamily),
                baselineShift = baseShift
            ),
            sStart,
            sEnd
        )
    }
}

private fun docAlignFromInt(code: Int): TextAlign = when (code) {
    1 -> TextAlign.Center
    2 -> TextAlign.End
    3 -> TextAlign.Justify
    else -> TextAlign.Start
}

private data class DocMatchLoc(
    val blockIdx: Int,
    val rowIdx: Int = -1,
    val colIdx: Int = -1,
    val localOcc: Int = 0
)

@Composable
private fun DocxViewerBody(
    rf: ResolvedFile,
    topPad: androidx.compose.ui.unit.Dp,
    query: String,
    findStepSeq: Int,
    findStepDir: Int,
    fontScale: Float,
    accent: Color,
    onFindResult: (Int, Int) -> Unit,
    onOpenImage: (Bitmap) -> Unit,
    onCopy: (String, String) -> Unit
) {
    val dark = LocalPalette.current.dark
    val docSurface = if (dark) Color(0xFF10141F) else Color.White
    val cachedBlocks = remember(rf.localFile.absolutePath, dark) { FileViewerEngine.peekCachedDocx(rf.localFile, dark) }
    var blocks by remember(rf.localFile.absolutePath, dark) { mutableStateOf<List<DocBlock>?>(cachedBlocks) }
    LaunchedEffect(rf.localFile.absolutePath, dark) {
        if (blocks == null) {
            blocks = withContext(Dispatchers.IO) { FileViewerEngine.parseDocx(rf.localFile, dark) }
        }
    }
    val list = blocks
    if (list == null) {
        ViewerDelayedLoadingHint("Parsing document…", topPad, docSurface)
        return
    }
    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(top = topPad), contentAlignment = Alignment.Center) {
            EmptyState(AppleIcons.Doc, "Empty or unsupported document", "Try 'Open with another app' from the menu.")
        }
        return
    }

    val matches = remember(list, query) {
        if (query.isBlank()) emptyList()
        else {
            val out = ArrayList<DocMatchLoc>()
            list.forEachIndexed { bIdx, b ->
                if (out.size >= 600) return@forEachIndexed
                if (b.tableRows.isNotEmpty()) {
                    b.tableRows.forEachIndexed { rIdx, row ->
                        row.forEachIndexed { cIdx, cell ->
                            val occ = findAllMatchRanges(cell, query).size
                            for (k in 0 until occ) {
                                if (out.size >= 600) break
                                out.add(DocMatchLoc(bIdx, rIdx, cIdx, k))
                            }
                        }
                    }
                } else if (b.text.isNotEmpty()) {
                    val occ = findAllMatchRanges(b.text, query).size
                    for (k in 0 until occ) {
                        if (out.size >= 600) break
                        out.add(DocMatchLoc(bIdx, -1, -1, k))
                    }
                }
            }
            out
        }
    }
    val totalMatches = matches.size
    var activeIdx by remember(list, query) { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    val zoomState = rememberViewerZoomState(rf.localFile.absolutePath, maxZoom = 4.5f)
    RegisterLazyListForScrollCapture(listState)

    LaunchedEffect(totalMatches, activeIdx, query) {
        if (query.isBlank() || totalMatches == 0) onFindResult(0, 0)
        else onFindResult(activeIdx.coerceIn(0, totalMatches - 1), totalMatches)
    }
    LaunchedEffect(findStepSeq) {
        if (findStepSeq > 0 && totalMatches > 0) {
            activeIdx = ((activeIdx + (if (findStepDir >= 0) 1 else -1)) % totalMatches + totalMatches) % totalMatches
        }
    }
    val activeLoc = matches.getOrNull(activeIdx.coerceIn(0, (totalMatches - 1).coerceAtLeast(0)))
    LaunchedEffect(activeLoc) {
        if (activeLoc != null) {
            listState.animateScrollToItem(activeLoc.blockIdx, scrollOffset = -90)
        }
    }

    val defaultInk = TextPrimary

    ViewerSmoothReveal(
        key = "${rf.localFile.absolutePath}_$dark",
        skipAnim = cachedBlocks != null,
        modifier = Modifier.fillMaxSize().background(docSurface)
    ) {
    ViewerZoomBox(
        state = zoomState,
        doubleTapZoom = 2.0f,
        pillBottomPadding = 20.dp
    ) {
        SelectionContainer {
            LazyColumn(
                state = listState,
                userScrollEnabled = !zoomState.isZoomed,
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = topPad + 4.dp, bottom = (if (query.isNotEmpty()) 140.dp else 48.dp) + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                verticalArrangement = Arrangement.spacedBy(0.dp),
                modifier = Modifier.fillMaxSize().background(docSurface)
            ) {
                itemsIndexed(list, key = { idx, _ -> idx }, contentType = { _, b -> when { b.isPageBreak -> 0; b.isBlankSpacer -> 1; b.image != null -> 2; b.tableRows.isNotEmpty() -> 3; else -> 4 } }) { bIdx, b ->
                    val padTop = b.spaceBeforeDp.coerceIn(0f, 34f).dp
                    val padBot = b.spaceAfterDp.coerceIn(0f, 28f).dp
                    val img = b.image

                    when {
                        b.isPageBreak -> {
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(Modifier.weight(1f).height(0.75.dp).background(Separator))
                                Text("Page break", color = TextTertiary, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
                                Box(Modifier.weight(1f).height(0.75.dp).background(Separator))
                            }
                        }
                        b.isBlankSpacer -> {
                            Spacer(Modifier.height((b.spaceAfterDp.coerceIn(4f, 20f) * fontScale).dp))
                        }
                        img != null && !img.isRecycled -> {
                            val imgAspect = (img.width.toFloat() / img.height.coerceAtLeast(1).toFloat()).coerceIn(0.4f, 3.2f)
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = padTop + 6.dp, bottom = padBot + 8.dp)
                                    .clickableHaptic { onOpenImage(img) },
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    bitmap = img.asImageBitmap(),
                                    contentDescription = "Embedded graphic",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(imgAspect)
                                        .heightIn(min = 80.dp, max = 440.dp)
                                )
                            }
                        }
                        b.tableRows.isNotEmpty() || b.richTableRows.isNotEmpty() -> {
                            val activeCell = if (activeLoc != null && activeLoc.blockIdx == bIdx && activeLoc.rowIdx >= 0) {
                                Triple(activeLoc.rowIdx, activeLoc.colIdx, activeLoc.localOcc)
                            } else null
                            Box(Modifier.fillMaxWidth().padding(top = padTop, bottom = padBot)) {
                                DocTableView(
                                    rows = b.tableRows,
                                    richRows = b.richTableRows,
                                    fontScale = fontScale,
                                    accent = accent,
                                    ink = TextPrimary,
                                    dark = dark,
                                    query = query,
                                    activeCellMatch = activeCell,
                                    onCopy = onCopy
                                )
                            }
                        }
                        else -> {
                            val baseSp = when (b.headingLevel) {
                                1 -> 23.5f
                                2 -> 19.5f
                                3 -> 17f
                                else -> 14.8f
                            }
                            val maxSpanSp = remember(b.spans, baseSp) {
                                b.spans.mapNotNull { it.fontSizeSp }.maxOrNull()?.coerceAtLeast(baseSp) ?: baseSp
                            }
                            val scaledBaseSp = (baseSp * fontScale).sp
                            val scaledLineSp = if (b.lineHeightExactSp != null) {
                                (maxOf(b.lineHeightExactSp, maxSpanSp * 1.18f) * fontScale).sp
                            } else {
                                (maxSpanSp * fontScale * b.lineHeightMult.coerceIn(1.22f, 2.1f)).sp
                            }
                            val textAlign = docAlignFromInt(b.alignment)
                            val paraInk = if (b.headingLevel > 0) (if (dark) Color.White else Color(0xFF060912))
                            else defaultInk.copy(alpha = if (dark) 0.86f else 0.88f)
                            val paraFontFam = remember(b.spans) {
                                resolveDocFontFamily(b.spans.firstOrNull()?.fontFamily ?: RichOfficeParser.FONT_SANS)
                            }
                            val baseAnnotated = remember(b, fontScale, dark) {
                                buildRichDocAnnotatedString(
                                    spans = b.spans,
                                    fallbackText = b.text,
                                    baseSp = baseSp,
                                    defaultBold = b.headingLevel > 0,
                                    defaultInk = paraInk,
                                    fontScale = fontScale,
                                    dark = dark
                                )
                            }

                            val localActive = if (activeLoc != null && activeLoc.blockIdx == bIdx && activeLoc.rowIdx < 0) {
                                activeLoc.localOcc
                            } else -1
                            val marker = b.listMarker ?: if (b.isBullet) "•" else null
                            val startPad = (if (marker != null) maxOf(b.indentLeftDp, 18f) else b.indentLeftDp).coerceIn(0f, 64f).dp
                            val endPad = b.indentRightDp.coerceIn(0f, 48f).dp
                            val effPadBot = if (marker != null) maxOf(b.spaceAfterDp, 8f).coerceIn(0f, 28f).dp else padBot
                            val paraBg = remember(b.bgColorArgb, dark) { adaptOfficeFillColor(b.bgColorArgb, dark) }

                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = startPad, end = endPad, top = padTop, bottom = effPadBot)
                                    .then(
                                        if (paraBg != null) {
                                            Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(paraBg)
                                                .padding(horizontal = 8.dp, vertical = 5.dp)
                                        } else Modifier
                                    )
                            ) {
                                if (marker != null) {
                                    val bulletInk = if (dark) Color.White.copy(alpha = 0.94f) else Color(0xFF111521)
                                    Row(Modifier.fillMaxWidth()) {
                                        Text(
                                            marker,
                                            color = bulletInk,
                                            fontSize = if (marker == "•") (baseSp * 1.18f * fontScale).sp else scaledBaseSp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = paraFontFam,
                                            lineHeight = scaledLineSp,
                                            modifier = Modifier.widthIn(min = 20.dp).padding(end = 10.dp)
                                        )
                                        GlowingFindText(
                                            text = baseAnnotated,
                                            query = query,
                                            activeLocalIndex = localActive,
                                            dark = dark,
                                            style = TextStyle(
                                                color = paraInk,
                                                fontSize = scaledBaseSp,
                                                fontFamily = paraFontFam,
                                                lineHeight = scaledLineSp,
                                                textAlign = textAlign
                                            ),
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                } else {
                                    val firstIndent = if (b.firstLineIndentDp > 1f && b.alignment in setOf(0, 3)) {
                                        TextIndent(firstLine = b.firstLineIndentDp.coerceIn(0f, 36f).sp)
                                    } else null
                                    GlowingFindText(
                                        text = baseAnnotated,
                                        query = query,
                                        activeLocalIndex = localActive,
                                        dark = dark,
                                        style = TextStyle(
                                            color = paraInk,
                                            fontSize = scaledBaseSp,
                                            fontFamily = paraFontFam,
                                            lineHeight = scaledLineSp,
                                            textAlign = textAlign,
                                            textIndent = firstIndent
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (b.hasBottomBorder) {
                                    Spacer(Modifier.height(4.dp))
                                    Box(Modifier.fillMaxWidth().height(1.dp).background(Separator))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

/**
 * High-fidelity Word/Office table renderer:
 *  - Supports rich per-cell formatting (`DocTableCell`: bold, italic, underline, strike, font size, font family,
 *    alignment left/center/right/justify, and cell shading) + integrated Glowing Find!
 */
@Composable
private fun DocTableView(
    rows: List<List<String>>,
    richRows: List<List<DocTableCell>> = emptyList(),
    fontScale: Float,
    accent: Color,
    ink: Color,
    dark: Boolean = LocalPalette.current.dark,
    query: String = "",
    activeCellMatch: Triple<Int, Int, Int>? = null,
    onCopy: ((String, String) -> Unit)? = null
) {
    val pal = FindGlowPalette.of(dark)
    val effectiveRich = remember(rows, richRows) {
        if (richRows.isNotEmpty()) richRows
        else rows.map { r -> r.map { DocTableCell(it) } }
    }
    val colCount = remember(effectiveRich) { effectiveRich.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1 }
    val normalized = remember(effectiveRich, colCount) {
        effectiveRich.map { r -> if (r.size < colCount) r + List(colCount - r.size) { DocTableCell("") } else r }
    }
    val idealWidthsDp = remember(normalized, colCount, fontScale) {
        List(colCount) { c ->
            var maxLineChars = 1
            for (r in normalized) {
                val cell = r[c].text.trim()
                for (ln in cell.lines()) {
                    if (ln.length > maxLineChars) maxLineChars = ln.length
                }
            }
            when {
                maxLineChars <= 3 -> (maxLineChars * 9f * fontScale + 22f).coerceIn(38f, 54f)
                else -> (maxLineChars * 7.8f * fontScale + 24f).coerceIn(72f, 250f)
            }
        }
    }
    val gridColor = ink.copy(alpha = if (dark) 0.28f else 0.22f)
    val outerBorder = ink.copy(alpha = if (dark) 0.36f else 0.28f)
    val hScroll = rememberScrollState()

    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val availF = maxWidth.value.coerceAtLeast(240f)
        val rawSum = idealWidthsDp.sum().coerceAtLeast(1f)
        val fitsScreen = rawSum <= availF
        val colWidths = remember(idealWidthsDp, availF, fitsScreen) {
            if (fitsScreen) {
                val scale = availF / rawSum
                idealWidthsDp.map { (it * scale).dp }
            } else {
                idealWidthsDp.map { it.dp }
            }
        }
        val totalWidth = remember(colWidths) {
            var sum = 0.dp
            for (w in colWidths) sum += w
            sum
        }

        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!fitsScreen) {
                Text(
                    "Table · $colCount columns · Swipe horizontally ↔",
                    color = ink.copy(alpha = 0.55f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 2.dp)
                )
            }
            val tblShape = RoundedCornerShape(2.dp)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(tblShape)
                    .background(Color.Transparent)
                    .border(1.dp, outerBorder, tblShape)
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(if (!fitsScreen) Modifier.horizontalScroll(hScroll) else Modifier)
                ) {
                    val hasExplicitCellShading = normalized.any { row -> row.any { adaptOfficeFillColor(it.bgColorArgb, dark) != null } }
                    normalized.forEachIndexed { rIdx, r ->
                        val isHeader = rIdx == 0 && normalized.size > 1
                        val rowBg = when {
                            hasExplicitCellShading -> Color.Transparent
                            isHeader -> ink.copy(alpha = if (dark) 0.07f else 0.05f)
                            else -> Color.Transparent
                        }
                        Row(
                            Modifier
                                .width(totalWidth)
                                .height(IntrinsicSize.Min)
                                .background(rowBg)
                        ) {
                            r.forEachIndexed { cIdx, cellObj ->
                                val cell = cellObj.text
                                val isCurCell = activeCellMatch != null && activeCellMatch.first == rIdx && activeCellMatch.second == cIdx
                                val cellMatched = query.isNotBlank() && cell.contains(query, true)
                                val customShd = adaptOfficeFillColor(cellObj.bgColorArgb, dark)
                                val cellBg = when {
                                    isCurCell -> pal.activeGlowOuter
                                    cellMatched -> pal.matchGlow
                                    customShd != null -> customShd
                                    else -> Color.Transparent
                                }
                                val cellInk = if (isHeader) ink else ink.copy(alpha = 0.92f)
                                val cellAlign = docAlignFromInt(cellObj.alignment)
                                val boxAlign = when (cellObj.alignment) {
                                    1 -> Alignment.Center
                                    2 -> Alignment.CenterEnd
                                    else -> Alignment.CenterStart
                                }
                                val cellAnnotated = remember(cellObj, isHeader, fontScale, dark, cellInk) {
                                    if (cellObj.spans.isEmpty()) {
                                        AnnotatedString(cell.ifBlank { " " })
                                    } else {
                                        buildRichDocAnnotatedString(
                                            spans = cellObj.spans,
                                            fallbackText = cell.ifBlank { " " },
                                            baseSp = 13f,
                                            defaultBold = isHeader,
                                            defaultInk = cellInk,
                                            fontScale = fontScale,
                                            dark = dark
                                        )
                                    }
                                }
                                Box(
                                    Modifier
                                        .width(colWidths[cIdx])
                                        .fillMaxHeight()
                                        .background(cellBg)
                                        .then(if (isCurCell) Modifier.border(1.2.dp, pal.activeRim) else Modifier)
                                        .then(
                                            if (onCopy != null && cell.isNotBlank()) {
                                                Modifier.clickableHaptic { onCopy(cell, "Cell copied") }
                                            } else Modifier
                                        )
                                        .padding(horizontal = 9.dp, vertical = 8.dp),
                                    contentAlignment = boxAlign
                                ) {
                                    GlowingFindText(
                                        text = cellAnnotated,
                                        query = query,
                                        activeLocalIndex = if (isCurCell) activeCellMatch.third else -1,
                                        dark = dark,
                                        style = TextStyle(
                                            color = cellInk,
                                            fontSize = (13f * fontScale).sp,
                                            fontWeight = if (isHeader && cellObj.spans.isEmpty()) FontWeight.SemiBold else FontWeight.Normal,
                                            fontFamily = resolveDocFontFamily(cellObj.spans.firstOrNull()?.fontFamily ?: RichOfficeParser.FONT_SANS),
                                            lineHeight = (18.5f * fontScale).sp,
                                            textAlign = cellAlign
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (cIdx < colCount - 1) {
                                    Box(Modifier.fillMaxHeight().width(0.75.dp).background(gridColor))
                                }
                            }
                        }
                        if (rIdx < normalized.lastIndex) {
                            Box(
                                Modifier
                                    .width(totalWidth)
                                    .height(if (isHeader) 1.dp else 0.75.dp)
                                    .background(if (isHeader) accent.copy(alpha = 0.35f) else gridColor)
                            )
                        }
                    }
                }
            }
        }
    }
}

// ── 6. Spreadsheet Viewer (XLSX / XLS / ODS / CSV / TSV — Styled Cells + Glowing Find) ──

private val PURE_NUMBER_RE = Regex("""^(?:[+-]?[\$€£₹]?\s*\d[\d,]*(?:\.\d+)?%?|\(\s*[\$€£₹]?\d[\d,]*(?:\.\d+)?\s*\)|\d{1,4}[/-]\d{1,2}[/-]\d{1,4})$""")

private fun isSpreadsheetNumeric(text: String): Boolean {
    if (text.isEmpty() || text.length > 28) return false
    val c0 = text[0]
    if (c0 !in '0'..'9' && c0 != '-' && c0 != '+' && c0 != '(' && c0 != '$' && c0 != '€' && c0 != '£' && c0 != '₹') return false
    return PURE_NUMBER_RE.matches(text)
}

@Composable
private fun SpreadsheetViewerBody(
    rf: ResolvedFile,
    topPad: androidx.compose.ui.unit.Dp,
    query: String,
    findStepSeq: Int,
    findStepDir: Int,
    fontScale: Float,
    accent: Color,
    onHeaderMeta: (String?) -> Unit = {},
    onFindResult: (Int, Int) -> Unit,
    onCopy: (String, String) -> Unit
) {
    val dark = LocalPalette.current.dark
    val sheetSurface = if (dark) Color(0xFF10141F) else Color.White
    val pal = FindGlowPalette.of(dark)
    val density = LocalDensity.current
    val cachedSheets = remember(rf.localFile.absolutePath) { FileViewerEngine.peekCachedSheets(rf.localFile) }
    var sheets by remember(rf.localFile.absolutePath) { mutableStateOf<List<SheetData>?>(cachedSheets) }
    var activeSheet by remember(rf.localFile.absolutePath) { mutableIntStateOf(0) }

    LaunchedEffect(rf.localFile.absolutePath) {
        if (sheets == null) {
            val loaded = withContext(Dispatchers.IO) {
                if (rf.kind == FileKind.CSV) {
                    val raw = FileViewerEngine.readTextBounded(rf.localFile, 1_500_000)
                    listOf(FileViewerEngine.parseCsv(raw, rf.ext == "tsv")).also {
                        FileViewerEngine.storeCachedSheets(rf.localFile, it)
                    }
                } else {
                    FileViewerEngine.parseXlsx(rf.localFile)
                }
            }
            sheets = loaded
        }
    }
    val list = sheets
    if (list == null) {
        ViewerDelayedLoadingHint("Loading spreadsheet…", topPad, sheetSurface)
        return
    }
    if (list.isEmpty()) {
        LaunchedEffect(Unit) { onHeaderMeta(null) }
        Box(Modifier.fillMaxSize().padding(top = topPad), contentAlignment = Alignment.Center) {
            EmptyState(AppleIcons.Sheet, "Empty spreadsheet", "No readable rows found in this file.")
        }
        return
    }
    val cur = list[activeSheet.coerceIn(0, list.lastIndex)]
    val headerRow = cur.rows.firstOrNull().orEmpty()
    val headerStyles = cur.cellStyles.firstOrNull().orEmpty()
    val dataRows = remember(cur) { if (cur.rows.size > 1) cur.rows.drop(1) else emptyList() }
    val dataStyles = remember(cur) { if (cur.cellStyles.size > 1) cur.cellStyles.drop(1) else emptyList() }

    // Surface `599 rows · 8 cols` cleanly inside the main top header right beside file size!
    LaunchedEffect(dataRows.size, headerRow.size) {
        onHeaderMeta("${dataRows.size} rows · ${headerRow.size} cols")
    }
    DisposableEffect(Unit) {
        onDispose { onHeaderMeta(null) }
    }

    val rawColWidthsDp = remember(cur, fontScale) {
        val cols = headerRow.size.coerceAtLeast(1)
        val sampleRows = if (dataRows.size <= 160) dataRows else (dataRows.take(120) + dataRows.takeLast(40))
        List(cols) { c ->
            var maxLen = headerRow.getOrNull(c)?.trim()?.length ?: 0
            for (r in sampleRows) {
                val l = r.getOrNull(c)?.trim()?.length ?: 0
                if (l > maxLen) maxLen = l
            }
            val contentIdeal = when {
                maxLen <= 3 -> (maxLen * 8.5f * fontScale + 24f).coerceIn(44f, 58f)
                maxLen <= 6 -> (maxLen * 8.0f * fontScale + 24f).coerceIn(58f, 84f)
                else -> (maxLen * 7.6f * fontScale + 24f).coerceIn(76f, 220f)
            }
            val explicit = cur.colWidthsDp.getOrNull(c)?.takeIf { it > 0f }
            if (explicit != null) {
                val expScaled = (explicit * fontScale.coerceIn(0.85f, 1.4f)).coerceIn(44f, 240f)
                if (maxLen <= 4) minOf(expScaled, contentIdeal + 14f).coerceAtLeast(44f)
                else maxOf(contentIdeal.coerceAtMost(150f), expScaled).coerceIn(46f, 240f)
            } else {
                contentIdeal
            }
        }
    }

    val cellMatches = remember(cur, query) {
        if (query.isBlank()) emptyList()
        else {
            val out = ArrayList<Pair<Int, Int>>()
            cur.rows.forEachIndexed { rIdx, r ->
                r.forEachIndexed { cIdx, cell ->
                    if (out.size < 600 && cell.contains(query, true)) out.add(rIdx to cIdx)
                }
            }
            out
        }
    }
    val totalMatches = cellMatches.size
    var activeIdx by remember(cur, query) { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    val hScroll = rememberScrollState()
    val scrollBridge = LocalViewerScrollBridge.current
    val zoomState = rememberViewerZoomState(rf.localFile.absolutePath, maxZoom = 4.5f)
    RegisterLazyListForScrollCapture(listState)

    LaunchedEffect(totalMatches, activeIdx, query) {
        if (query.isBlank() || totalMatches == 0) onFindResult(0, 0)
        else onFindResult(activeIdx.coerceIn(0, totalMatches - 1), totalMatches)
    }
    LaunchedEffect(findStepSeq) {
        if (findStepSeq > 0 && totalMatches > 0) {
            activeIdx = ((activeIdx + (if (findStepDir >= 0) 1 else -1)) % totalMatches + totalMatches) % totalMatches
        }
    }
    val activeCell = cellMatches.getOrNull(activeIdx.coerceIn(0, (totalMatches - 1).coerceAtLeast(0)))

    val headerBg = if (dark) Color(0xFF17243A) else Color(0xFFEAF1FB)
    val gridLine = if (dark) Color.White.copy(alpha = 0.11f) else Color(0xFF0F172A).copy(alpha = 0.11f)

    @Composable
    fun SheetCellBox(
        text: String,
        cs: SheetCellStyle?,
        widthDp: Float,
        isHeader: Boolean,
        isCur: Boolean,
        isHit: Boolean,
        clickable: Boolean
    ) {
        val customFill = adaptOfficeFillColor(cs?.bgColorArgb, dark)
        val cellBg = when {
            isCur -> pal.activeGlowOuter
            isHit -> pal.matchGlow
            customFill != null -> customFill
            else -> Color.Transparent
        }
        val isNumericCell = !isHeader && isSpreadsheetNumeric(text)
        val effectiveAlign = when {
            cs != null && cs.alignment >= 0 -> cs.alignment
            isHeader && text.isBlank() -> 1 // Center blank header marker cleanly
            isNumericCell -> 2              // Excel / Google Sheets standard right-aligned numbers & dates
            else -> 0
        }
        val tAlign = docAlignFromInt(effectiveAlign)
        val deco = when {
            cs?.underline == true && cs.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
            cs?.underline == true -> TextDecoration.Underline
            cs?.strike == true -> TextDecoration.LineThrough
            else -> TextDecoration.None
        }
        val cellColor = adaptOfficeColor(cs?.textColorArgb, TextPrimary, dark)
        val fSize = ((cs?.fontSizeSp ?: 12.5f) * fontScale).sp
        val fWeight = when {
            cs?.bold == true -> FontWeight.Bold
            isHeader -> FontWeight.Bold
            else -> FontWeight.Normal
        }
        val fStyle = if (cs?.italic == true) FontStyle.Italic else FontStyle.Normal
        val fFam = resolveDocFontFamily(cs?.fontFamily ?: RichOfficeParser.FONT_SANS)

        Box(
            Modifier
                .width(widthDp.dp)
                .fillMaxHeight()
                .background(cellBg)
                .then(if (isCur) Modifier.border(1.2.dp, pal.activeRim) else Modifier)
                .then(if (clickable && text.isNotBlank()) Modifier.clickableHaptic { onCopy(text, "Cell copied") } else Modifier)
                .padding(horizontal = 9.dp, vertical = if (isHeader) 9.dp else 7.5.dp),
            contentAlignment = when (effectiveAlign) {
                1 -> Alignment.Center
                2 -> Alignment.CenterEnd
                else -> Alignment.CenterStart
            }
        ) {
            GlowingFindText(
                text = AnnotatedString(if (isHeader) text.ifBlank { "—" } else text),
                query = query,
                activeLocalIndex = if (isCur) 0 else -1,
                dark = dark,
                style = TextStyle(
                    color = cellColor,
                    fontSize = fSize,
                    lineHeight = (fSize.value * 1.36f).sp,
                    fontWeight = fWeight,
                    fontStyle = fStyle,
                    textDecoration = deco,
                    fontFamily = fFam,
                    textAlign = tAlign,
                    fontFeatureSettings = if (isNumericCell) "tnum" else null
                ),
                maxLines = if (isHeader) 2 else 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    ViewerSmoothReveal(
        key = rf.localFile.absolutePath,
        skipAnim = cachedSheets != null,
        modifier = Modifier.fillMaxSize().background(sheetSurface)
    ) {
    Column(Modifier.fillMaxSize().padding(top = topPad)) {
        if (list.size > 1) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                list.forEachIndexed { idx, s ->
                    ViewerMiniChip(s.name, active = idx == activeSheet, accent = accent) { activeSheet = idx }
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val availW = maxWidth.value.coerceAtLeast(240f)
            val colWidthsDp = remember(rawColWidthsDp, availW) {
                val sum = rawColWidthsDp.sum().coerceAtLeast(1f)
                if (sum < availW) {
                    val scale = availW / sum
                    rawColWidthsDp.map { it * scale }
                } else {
                    rawColWidthsDp
                }
            }
            val totalRowW = remember(colWidthsDp) {
                (colWidthsDp.sum() + (colWidthsDp.size - 1).coerceAtLeast(0) * 0.6f).dp
            }

            LaunchedEffect(activeCell, colWidthsDp) {
                if (activeCell != null) {
                    val (rIdx, cIdx) = activeCell
                    if (rIdx > 0) {
                        listState.animateScrollToItem((rIdx - 1).coerceAtLeast(0), scrollOffset = -40)
                    } else {
                        listState.animateScrollToItem(0)
                    }
                    var leftDp = 0f
                    for (k in 0 until cIdx.coerceAtMost(colWidthsDp.size)) leftDp += colWidthsDp[k]
                    val targetPx = with(density) { (leftDp - 36f).dp.toPx().toInt() }.coerceAtLeast(0)
                    hScroll.animateScrollTo(targetPx)
                }
            }

            ViewerZoomBox(
                state = zoomState,
                doubleTapZoom = 2.0f,
                pillBottomPadding = 20.dp,
                modifier = Modifier.fillMaxSize()
            ) {
                Column(Modifier.fillMaxSize().background(sheetSurface)) {
                    // Sticky Pinned Header Row (always visible while scrolling, synchronized with horizontal scroll & zoom!)
                    if (headerRow.isNotEmpty()) {
                        Box(Modifier.fillMaxWidth().height(0.75.dp).background(accent.copy(alpha = 0.30f)))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(hScroll)
                                .width(totalRowW)
                                .height(IntrinsicSize.Min)
                                .background(headerBg)
                        ) {
                            headerRow.forEachIndexed { cIdx, cell ->
                                val isCur = activeCell != null && activeCell.first == 0 && activeCell.second == cIdx
                                val isHit = query.isNotBlank() && cell.contains(query, true)
                                SheetCellBox(
                                    text = cell,
                                    cs = headerStyles.getOrNull(cIdx),
                                    widthDp = colWidthsDp.getOrElse(cIdx) { 96f },
                                    isHeader = true,
                                    isCur = isCur,
                                    isHit = isHit,
                                    clickable = false
                                )
                                if (cIdx < headerRow.lastIndex) {
                                    Box(Modifier.fillMaxHeight().width(0.6.dp).background(gridLine))
                                }
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp).background(accent.copy(alpha = 0.34f)))
                    }

                    LazyColumn(
                        state = listState,
                        userScrollEnabled = !zoomState.isZoomed,
                        contentPadding = PaddingValues(bottom = (if (query.isNotEmpty()) 140.dp else 28.dp) + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(sheetSurface)
                            .onGloballyPositioned { coords ->
                                if (coords.isAttached) {
                                    val r = coords.boundsInWindow()
                                    scrollBridge?.updateActiveViewport(r.top.roundToInt(), r.bottom.roundToInt())
                                }
                            }
                    ) {
                        itemsIndexed(dataRows, key = { i, _ -> i }, contentType = { _, _ -> "sheetRow" }) { rIdx, r ->
                            val globalRow = rIdx + 1
                            val rowSt = dataStyles.getOrNull(rIdx).orEmpty()
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(hScroll)
                                    .width(totalRowW)
                                    .height(IntrinsicSize.Min)
                                    .background(if (rIdx % 2 == 0) TextPrimary.copy(alpha = 0.032f) else Color.Transparent)
                            ) {
                                r.forEachIndexed { cIdx, cell ->
                                    val isCur = activeCell != null && activeCell.first == globalRow && activeCell.second == cIdx
                                    val isHit = query.isNotBlank() && cell.contains(query, true)
                                    SheetCellBox(
                                        text = cell,
                                        cs = rowSt.getOrNull(cIdx),
                                        widthDp = colWidthsDp.getOrElse(cIdx) { 96f },
                                        isHeader = false,
                                        isCur = isCur,
                                        isHit = isHit,
                                        clickable = true
                                    )
                                    if (cIdx < r.lastIndex) {
                                        Box(Modifier.fillMaxHeight().width(0.6.dp).background(gridLine))
                                    }
                                }
                            }
                            Box(Modifier.fillMaxWidth().height(0.5.dp).background(gridLine))
                        }
                    }
                }
            }
        }
    }
    }
}

// ── 7. Presentation Viewer (PPT / PPTX / ODP / Keynote — Rich Widescreen Slide Deck) ──

private fun isLightArgb(argb: Int): Boolean {
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    val luma = 0.299f * r + 0.587f * g + 0.114f * b
    return luma > 145f
}

private data class SlideMatchLoc(
    val slideIdx: Int,
    val field: Int,
    val itemIdx: Int = 0,
    val rowIdx: Int = -1,
    val colIdx: Int = -1,
    val localOcc: Int = 0
)

private val pptFontFamilies: Array<FontFamily> by lazy {
    arrayOf(
        FontFamily.SansSerif,
        FontFamily.Serif,
        FontFamily.Monospace,
        FontFamily.Cursive,
        FontFamily(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL)),
        FontFamily(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL)),
        FontFamily(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)),
        FontFamily(android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.NORMAL)),
        FontFamily(android.graphics.Typeface.create("serif", android.graphics.Typeface.NORMAL))
    )
}

private fun resolvePptFontFamily(styleId: Int, fontName: String?, embeddedFonts: Map<String, String>): Pair<FontFamily, Boolean> {
    if (!fontName.isNullOrBlank() && embeddedFonts.isNotEmpty()) {
        val path = embeddedFonts[fontName.lowercase(Locale.US)]
        val tf = PptxMediaLoader.getTypeface(path)
        if (tf != null) return FontFamily(tf) to true
    }
    return pptFontFamilies.getOrElse(styleId) { FontFamily.SansSerif } to false
}

private fun presetGeometryShape(prstGeom: String, cornerRatio: Float, wPx: Float, hPx: Float): androidx.compose.ui.graphics.Shape {
    val g = prstGeom.lowercase(Locale.US)
    val minSide = minOf(wPx, hPx).coerceAtLeast(1f)
    return when {
        g == "ellipse" || g == "oval" -> CircleShape
        g == "roundrect" || g == "round2samerect" || g == "round1rect" || g == "wedgeroundrectcallout" ->
            RoundedCornerShape((minSide * cornerRatio.coerceIn(0f, 0.5f)).dp)
        g == "triangle" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            moveTo(sz.width * 0.5f, 0f); lineTo(sz.width, sz.height); lineTo(0f, sz.height); close()
        }
        g == "rttriangle" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            moveTo(0f, 0f); lineTo(sz.width, sz.height); lineTo(0f, sz.height); close()
        }
        g == "diamond" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            moveTo(sz.width * 0.5f, 0f); lineTo(sz.width, sz.height * 0.5f)
            lineTo(sz.width * 0.5f, sz.height); lineTo(0f, sz.height * 0.5f); close()
        }
        g == "parallelogram" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val dx = sz.width * 0.18f
            moveTo(dx, 0f); lineTo(sz.width, 0f); lineTo(sz.width - dx, sz.height); lineTo(0f, sz.height); close()
        }
        g == "trapezoid" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val dx = sz.width * 0.16f
            moveTo(dx, 0f); lineTo(sz.width - dx, 0f); lineTo(sz.width, sz.height); lineTo(0f, sz.height); close()
        }
        g == "pentagon" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            moveTo(sz.width * 0.5f, 0f); lineTo(sz.width, sz.height * 0.38f)
            lineTo(sz.width * 0.81f, sz.height); lineTo(sz.width * 0.19f, sz.height)
            lineTo(0f, sz.height * 0.38f); close()
        }
        g == "hexagon" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val dx = sz.width * 0.22f
            moveTo(dx, 0f); lineTo(sz.width - dx, 0f); lineTo(sz.width, sz.height * 0.5f)
            lineTo(sz.width - dx, sz.height); lineTo(dx, sz.height); lineTo(0f, sz.height * 0.5f); close()
        }
        g == "octagon" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val dx = sz.width * 0.29f; val dy = sz.height * 0.29f
            moveTo(dx, 0f); lineTo(sz.width - dx, 0f); lineTo(sz.width, dy); lineTo(sz.width, sz.height - dy)
            lineTo(sz.width - dx, sz.height); lineTo(dx, sz.height); lineTo(0f, sz.height - dy); lineTo(0f, dy); close()
        }
        g == "chevron" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val tip = minOf(sz.width * 0.25f, sz.height * 0.5f)
            moveTo(0f, 0f); lineTo(sz.width - tip, 0f); lineTo(sz.width, sz.height * 0.5f)
            lineTo(sz.width - tip, sz.height); lineTo(0f, sz.height); lineTo(tip, sz.height * 0.5f); close()
        }
        g == "homeplate" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val tip = minOf(sz.width * 0.25f, sz.height * 0.5f)
            moveTo(0f, 0f); lineTo(sz.width - tip, 0f); lineTo(sz.width, sz.height * 0.5f)
            lineTo(sz.width - tip, sz.height); lineTo(0f, sz.height); close()
        }
        g == "rightarrow" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val head = minOf(sz.width * 0.35f, sz.height * 0.65f)
            moveTo(0f, sz.height * 0.25f); lineTo(sz.width - head, sz.height * 0.25f)
            lineTo(sz.width - head, 0f); lineTo(sz.width, sz.height * 0.5f)
            lineTo(sz.width - head, sz.height); lineTo(sz.width - head, sz.height * 0.75f)
            lineTo(0f, sz.height * 0.75f); close()
        }
        g == "leftarrow" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val head = minOf(sz.width * 0.35f, sz.height * 0.65f)
            moveTo(sz.width, sz.height * 0.25f); lineTo(head, sz.height * 0.25f)
            lineTo(head, 0f); lineTo(0f, sz.height * 0.5f)
            lineTo(head, sz.height); lineTo(head, sz.height * 0.75f)
            lineTo(sz.width, sz.height * 0.75f); close()
        }
        g == "uparrow" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val head = minOf(sz.height * 0.35f, sz.width * 0.65f)
            moveTo(sz.width * 0.5f, 0f); lineTo(sz.width, head); lineTo(sz.width * 0.75f, head)
            lineTo(sz.width * 0.75f, sz.height); lineTo(sz.width * 0.25f, sz.height)
            lineTo(sz.width * 0.25f, head); lineTo(0f, head); close()
        }
        g == "downarrow" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val head = minOf(sz.height * 0.35f, sz.width * 0.65f)
            moveTo(sz.width * 0.25f, 0f); lineTo(sz.width * 0.75f, 0f)
            lineTo(sz.width * 0.75f, sz.height - head); lineTo(sz.width, sz.height - head)
            lineTo(sz.width * 0.5f, sz.height); lineTo(0f, sz.height - head)
            lineTo(sz.width * 0.25f, sz.height - head); close()
        }
        g == "star5" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val cx = sz.width * 0.5f; val cy = sz.height * 0.52f
            val rx = sz.width * 0.5f; val ry = sz.height * 0.5f
            for (k in 0 until 10) {
                val r = if (k % 2 == 0) 1f else 0.40f
                val ang = Math.toRadians(-90.0 + k * 36.0)
                val px = cx + (kotlin.math.cos(ang) * rx * r).toFloat()
                val py = cy + (kotlin.math.sin(ang) * ry * r).toFloat()
                if (k == 0) moveTo(px, py) else lineTo(px, py)
            }
            close()
        }
        g == "plus" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val t = 0.32f
            moveTo(sz.width * t, 0f); lineTo(sz.width * (1f - t), 0f)
            lineTo(sz.width * (1f - t), sz.height * t); lineTo(sz.width, sz.height * t)
            lineTo(sz.width, sz.height * (1f - t)); lineTo(sz.width * (1f - t), sz.height * (1f - t))
            lineTo(sz.width * (1f - t), sz.height); lineTo(sz.width * t, sz.height)
            lineTo(sz.width * t, sz.height * (1f - t)); lineTo(0f, sz.height * (1f - t))
            lineTo(0f, sz.height * t); lineTo(sz.width * t, sz.height * t); close()
        }
        g == "snip1rect" || g == "snip2samerect" -> androidx.compose.foundation.shape.GenericShape { sz, _ ->
            val d = minOf(sz.width, sz.height) * 0.18f
            moveTo(if (g == "snip2samerect") d else 0f, 0f)
            lineTo(sz.width - d, 0f); lineTo(sz.width, d)
            lineTo(sz.width, sz.height); lineTo(0f, sz.height)
            if (g == "snip2samerect") lineTo(0f, d)
            close()
        }
        else -> RectangleShape
    }
}

@Composable
private fun rememberLazyPptBitmap(
    directBitmap: Bitmap?,
    filePath: String,
    zipPath: String?,
    cropL: Int,
    cropT: Int,
    cropR: Int,
    cropB: Int,
    maxDim: Int
): Bitmap? {
    if (directBitmap != null && !directBitmap.isRecycled) return directBitmap
    if (filePath.isEmpty() || zipPath.isNullOrEmpty()) return null
    val cached = remember(filePath, zipPath, cropL, cropT, cropR, cropB) {
        PptxMediaLoader.getCached(filePath, zipPath, cropL, cropT, cropR, cropB)
    }
    var loaded by remember(filePath, zipPath, cropL, cropT, cropR, cropB) { mutableStateOf(cached) }
    LaunchedEffect(filePath, zipPath, cropL, cropT, cropR, cropB) {
        if (loaded == null || loaded?.isRecycled == true) {
            loaded = withContext(Dispatchers.IO) {
                PptxMediaLoader.load(filePath, zipPath, cropL, cropT, cropR, cropB, maxDim)
            }
        }
    }
    return loaded?.takeIf { !it.isRecycled }
}

@Composable
private fun AccuratePositionedSlideCanvas(
    slide: SlideData,
    dark: Boolean,
    fullscreen: Boolean,
    query: String,
    activeMatch: SlideMatchLoc?,
    onOpenImage: ((Bitmap) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val aspect = (slide.widthPt / slide.heightPt.coerceAtLeast(1f)).coerceIn(0.5f, 3.0f)
    val bgColor = remember(slide.bgColorArgb) {
        slide.bgColorArgb?.let { Color(it) } ?: Color.White
    }
    val lightCanvas = remember(slide.bgColorArgb) {
        val raw = slide.bgColorArgb
        if (raw != null) isLightArgb(raw) else true
    }
    val defaultInk = if (lightCanvas) Color(0xFF111521) else Color(0xFFF4F7FC)
    val pal = FindGlowPalette.of(!lightCanvas)
    val borderCol = when {
        activeMatch != null -> pal.activeRim
        dark -> Color.White.copy(alpha = 0.14f)
        else -> Color(0xFF0F172A).copy(alpha = 0.12f)
    }
    // Sharp 90-degree slide corners (exact 1:1 PowerPoint / Google Slides fidelity — zero rounded corner clipping!)
    val shape = RectangleShape
    val maxImgDim = if (fullscreen) (if (PerfTier.low) 1080 else 1600) else (if (PerfTier.low) 840 else 1200)

    val transAnim = remember(slide.number, fullscreen) {
        androidx.compose.animation.core.Animatable(if (fullscreen && slide.transitionType != "none") 0f else 1f)
    }
    LaunchedEffect(slide.number, fullscreen) {
        if (fullscreen && slide.transitionType != "none") {
            transAnim.snapTo(0f)
            transAnim.animateTo(
                1f,
                tween(
                    durationMillis = slide.transitionDurationMs.coerceIn(180, 900),
                    easing = androidx.compose.animation.core.FastOutSlowInEasing
                )
            )
        } else {
            transAnim.snapTo(1f)
        }
    }

    val tp = transAnim.value
    BoxWithConstraints(
        modifier
            .then(
                if (fullscreen) Modifier.fillMaxSize()
                else Modifier.fillMaxWidth().aspectRatio(aspect)
            ),
        contentAlignment = Alignment.Center
    ) {
        val slideW = if (fullscreen) {
            minOf(maxWidth, maxHeight * aspect)
        } else {
            maxWidth
        }
        val slideH = slideW / aspect
        val dpPerPt = slideW.value / slide.widthPt.coerceAtLeast(1f)
        val density = LocalDensity.current

        Box(
            Modifier
                .size(width = slideW, height = slideH)
                .graphicsLayer {
                    if (fullscreen && tp < 0.999f) {
                        when (slide.transitionType) {
                            "zoom" -> {
                                alpha = tp
                                val sc = 0.86f + 0.14f * tp
                                scaleX = sc; scaleY = sc
                            }
                            "push", "cover", "uncover" -> {
                                alpha = 0.35f + 0.65f * tp
                                val shift = (1f - tp) * size.width * 0.18f
                                translationX = if (slide.transitionDir == "r") -shift else shift
                            }
                            else -> {
                                alpha = tp
                            }
                        }
                    }
                }
                .clip(shape)
                .background(bgColor)
                .border(0.75.dp, borderCol, shape)
        ) {
            // 1. Background Gradient / Lazy Background Image
            if (slide.bgGradientColors.size >= 2) {
                val cols = remember(slide.bgGradientColors) { slide.bgGradientColors.map { Color(it) } }
                val rad = Math.toRadians(slide.bgGradientAngleDeg.toDouble())
                val dx = kotlin.math.cos(rad).toFloat()
                val dy = kotlin.math.sin(rad).toFloat()
                Box(
                    Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val cx = size.width * 0.5f
                            val cy = size.height * 0.5f
                            val len = kotlin.math.hypot(size.width.toDouble(), size.height.toDouble()).toFloat() * 0.5f
                            drawRect(
                                Brush.linearGradient(
                                    colors = cols,
                                    start = androidx.compose.ui.geometry.Offset(cx - dx * len, cy - dy * len),
                                    end = androidx.compose.ui.geometry.Offset(cx + dx * len, cy + dy * len)
                                )
                            )
                        }
                )
            }
            val bgBmp = rememberLazyPptBitmap(
                directBitmap = slide.bgImage,
                filePath = slide.sourceFilePath,
                zipPath = slide.bgImageZipPath,
                cropL = slide.bgCropL,
                cropT = slide.bgCropT,
                cropR = slide.bgCropR,
                cropB = slide.bgCropB,
                maxDim = maxImgDim
            )
            if (bgBmp != null) {
                Image(
                    bitmap = bgBmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // 2. Render every positioned SlideElement in exact Z-order
            slide.elements.forEachIndexed { elIdx, el ->
                val xDp = (el.xPt * dpPerPt).dp
                val yDp = (el.yPt * dpPerPt).dp
                val wDp = (el.wPt * dpPerPt).coerceAtLeast(1f).dp
                val hDp = (el.hPt * dpPerPt).coerceAtLeast(1f).dp

                val elAnim = remember(slide.number, elIdx, fullscreen) {
                    androidx.compose.animation.core.Animatable(
                        if (fullscreen && el.animType != "none" && el.animOrder > 0) 0f else 1f
                    )
                }
                LaunchedEffect(slide.number, elIdx, fullscreen) {
                    if (fullscreen && el.animType != "none" && el.animOrder > 0) {
                        elAnim.snapTo(0f)
                        delay((el.animOrder.coerceAtMost(12) * 160L))
                        elAnim.animateTo(1f, tween(340, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                    } else {
                        elAnim.snapTo(1f)
                    }
                }
                val ep = elAnim.value

                val elemMod = Modifier
                    .offset(x = xDp, y = yDp)
                    .size(width = wDp, height = hDp)
                    .graphicsLayer {
                        if (el.rotationDeg != 0f) rotationZ = el.rotationDeg
                        if (el.flipH) scaleX = -1f
                        if (el.flipV) scaleY = -1f
                        if (fullscreen && ep < 0.999f) {
                            alpha = ep
                            when (el.animType) {
                                "flyIn" -> translationY = (1f - ep) * 28f
                                "floatIn" -> translationY = (1f - ep) * 14f
                                "zoom" -> {
                                    val s = 0.82f + 0.18f * ep
                                    scaleX = (if (el.flipH) -1f else 1f) * s
                                    scaleY = (if (el.flipV) -1f else 1f) * s
                                }
                            }
                        }
                    }

                when (el.kind) {
                    "image" -> {
                        val b = rememberLazyPptBitmap(
                            directBitmap = el.image,
                            filePath = slide.sourceFilePath,
                            zipPath = el.imageZipPath,
                            cropL = el.srcCropL,
                            cropT = el.srcCropT,
                            cropR = el.srcCropR,
                            cropB = el.srcCropB,
                            maxDim = maxImgDim
                        )
                        val imgShape = presetGeometryShape(el.prstGeom, el.cornerRadiusRatio, wDp.value, hDp.value)
                        if (b != null) {
                            Image(
                                bitmap = b.asImageBitmap(),
                                contentDescription = "Slide ${slide.number} image",
                                contentScale = ContentScale.FillBounds,
                                modifier = elemMod
                                    .clip(imgShape)
                                    .then(
                                        if (el.strokeColorArgb != null && el.strokeWidthPt > 0f) {
                                            Modifier.border((el.strokeWidthPt * dpPerPt).coerceAtLeast(0.6f).dp, Color(el.strokeColorArgb), imgShape)
                                        } else Modifier
                                    )
                                    .then(if (onOpenImage != null) Modifier.clickableHaptic { onOpenImage(b) } else Modifier)
                            )
                        } else {
                            Box(
                                elemMod
                                    .clip(imgShape)
                                    .background(if (lightCanvas) Color(0x0F0F172A) else Color(0x14FFFFFF), imgShape)
                            )
                        }
                    }
                    "line" -> {
                        val col = el.strokeColorArgb?.let { Color(it) } ?: defaultInk.copy(alpha = 0.45f)
                        val swPx = (el.strokeWidthPt.coerceAtLeast(0.8f) * dpPerPt * density.density).coerceAtLeast(1.2f)
                        val dashEff = if (el.strokeDashed) androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(swPx * 4f, swPx * 2.5f), 0f) else null
                        androidx.compose.foundation.Canvas(elemMod) {
                            val isHoriz = el.hPt <= 1.2f && el.wPt > 2f
                            val isVert = el.wPt <= 1.2f && el.hPt > 2f
                            val p0 = when {
                                isHoriz -> androidx.compose.ui.geometry.Offset(0f, size.height * 0.5f)
                                isVert -> androidx.compose.ui.geometry.Offset(size.width * 0.5f, 0f)
                                else -> androidx.compose.ui.geometry.Offset(0f, 0f)
                            }
                            val p1 = when {
                                isHoriz -> androidx.compose.ui.geometry.Offset(size.width, size.height * 0.5f)
                                isVert -> androidx.compose.ui.geometry.Offset(size.width * 0.5f, size.height)
                                else -> androidx.compose.ui.geometry.Offset(size.width, size.height)
                            }
                            drawLine(color = col, start = p0, end = p1, strokeWidth = swPx, pathEffect = dashEff)
                            fun drawArrow(from: androidx.compose.ui.geometry.Offset, tip: androidx.compose.ui.geometry.Offset) {
                                val ang = kotlin.math.atan2((tip.y - from.y).toDouble(), (tip.x - from.x).toDouble())
                                val aLen = (swPx * 4.5f).coerceIn(6f, 22f)
                                val spread = Math.toRadians(28.0)
                                val path = androidx.compose.ui.graphics.Path().apply {
                                    moveTo(tip.x, tip.y)
                                    lineTo(tip.x - (aLen * kotlin.math.cos(ang - spread)).toFloat(), tip.y - (aLen * kotlin.math.sin(ang - spread)).toFloat())
                                    lineTo(tip.x - (aLen * kotlin.math.cos(ang + spread)).toFloat(), tip.y - (aLen * kotlin.math.sin(ang + spread)).toFloat())
                                    close()
                                }
                                drawPath(path, color = col)
                            }
                            if (el.tailArrow) drawArrow(p0, p1)
                            if (el.headArrow) drawArrow(p1, p0)
                        }
                    }
                    "table" -> {
                        val richRows = el.slideTableRows
                        val colW = el.tableColWeights
                        val rowW = el.tableRowWeights
                        Column(
                            elemMod
                                .border(0.6.dp, defaultInk.copy(alpha = 0.22f), RectangleShape)
                        ) {
                            richRows.forEachIndexed { rIdx, row ->
                                val rWeight = rowW.getOrNull(rIdx)?.coerceAtLeast(1f) ?: 1f
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .weight(rWeight)
                                ) {
                                    var cCursor = 0
                                    row.forEach { cell ->
                                        val span = cell.gridSpan.coerceAtLeast(1)
                                        var spanW = 0f
                                        for (s in 0 until span) {
                                            spanW += colW.getOrNull(cCursor + s)?.coerceAtLeast(1f) ?: 1f
                                        }
                                        cCursor += span
                                        if (cell.hMerge) return@forEach
                                        val cFill = cell.bgColorArgb?.let { Color(it) } ?: Color.Transparent
                                        val cLight = cell.bgColorArgb?.let { isLightArgb(it) } ?: lightCanvas
                                        val cDefaultInk = if (cLight) Color(0xFF111521) else Color(0xFFF4F7FC)
                                        val cBorder = cell.borderColorArgb?.let { Color(it) } ?: defaultInk.copy(alpha = 0.16f)
                                        val vAl = when (cell.verticalAnchor) {
                                            0 -> Alignment.TopStart
                                            2 -> Alignment.BottomStart
                                            else -> Alignment.CenterStart
                                        }
                                        Box(
                                            Modifier
                                                .weight(spanW.coerceAtLeast(1f))
                                                .fillMaxHeight()
                                                .background(cFill)
                                                .border(0.45.dp, cBorder)
                                                .padding(horizontal = (3.5f * dpPerPt).dp, vertical = (2f * dpPerPt).dp),
                                            contentAlignment = vAl
                                        ) {
                                            if (cell.paragraphs.isNotEmpty() && !cell.vMerge) {
                                                Column(Modifier.fillMaxWidth()) {
                                                    cell.paragraphs.forEach { cp ->
                                                        val cMaxPt = cp.runs.mapNotNull { it.fontSizePt }.maxOrNull() ?: 12f
                                                        val cBaseSp = with(density) { (cMaxPt * 0.96f * dpPerPt).coerceIn(4.5f, 32f).dp.toSp() }
                                                        val cAnn = remember(cp, dpPerPt, cDefaultInk, slide.embeddedFonts) {
                                                            buildAnnotatedString {
                                                                cp.runs.forEach { run ->
                                                                    val (ff, isEmbed) = resolvePptFontFamily(run.fontFamily, run.fontName, slide.embeddedFonts)
                                                                    val metricK = if (isEmbed) 1.0f else 0.96f
                                                                    val rSp = with(density) { ((run.fontSizePt ?: cMaxPt) * metricK * dpPerPt).coerceIn(4.5f, 32f).dp.toSp() }
                                                                    pushStyle(
                                                                        SpanStyle(
                                                                            color = run.colorArgb?.let { Color(it) } ?: cDefaultInk,
                                                                            fontSize = rSp,
                                                                            fontWeight = if (run.bold) FontWeight.Bold else FontWeight.Normal,
                                                                            fontStyle = if (run.italic) FontStyle.Italic else FontStyle.Normal,
                                                                            fontFamily = ff,
                                                                            textDecoration = if (run.underline) TextDecoration.Underline else TextDecoration.None,
                                                                            background = run.highlightArgb?.let { Color(it) } ?: Color.Unspecified
                                                                        )
                                                                    )
                                                                    append(if (run.allCaps) run.text.uppercase(Locale.getDefault()) else run.text)
                                                                    pop()
                                                                }
                                                            }
                                                        }
                                                        GlowingFindText(
                                                            text = cAnn,
                                                            query = query,
                                                            activeLocalIndex = -1,
                                                            dark = !cLight,
                                                            overflow = TextOverflow.Visible,
                                                            style = TextStyle(
                                                                color = cDefaultInk,
                                                                fontSize = cBaseSp,
                                                                lineHeight = cBaseSp * cp.lineHeightMult,
                                                                textAlign = when (cp.align) {
                                                                    1 -> TextAlign.Center
                                                                    2 -> TextAlign.End
                                                                    3 -> TextAlign.Justify
                                                                    else -> TextAlign.Start
                                                                },
                                                                platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false)
                                                            ),
                                                            modifier = Modifier.fillMaxWidth()
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        val shapeGeom = presetGeometryShape(el.prstGeom, el.cornerRadiusRatio, wDp.value, hDp.value)
                        val fImg = rememberLazyPptBitmap(
                            directBitmap = el.fillImage,
                            filePath = slide.sourceFilePath,
                            zipPath = el.imageZipPath,
                            cropL = el.srcCropL,
                            cropT = el.srcCropT,
                            cropR = el.srcCropR,
                            cropB = el.srcCropB,
                            maxDim = maxImgDim
                        )
                        val hasVisualBox = el.fillColorArgb != null || el.fillGradientColors.size >= 2 || fImg != null ||
                            (el.strokeColorArgb != null && el.strokeWidthPt > 0f)
                        val shapeIsLight = el.fillColorArgb?.let { isLightArgb(it) }
                            ?: el.fillGradientColors.firstOrNull()?.let { isLightArgb(it) }
                            ?: lightCanvas
                        val shapeDefaultInk = if (shapeIsLight) Color(0xFF111521) else Color(0xFFF4F7FC)
                        val vAlign = when {
                            el.anchorCenter && el.verticalAnchor == 1 -> Alignment.Center
                            el.anchorCenter && el.verticalAnchor == 2 -> Alignment.BottomCenter
                            el.anchorCenter -> Alignment.TopCenter
                            el.verticalAnchor == 1 -> Alignment.CenterStart
                            el.verticalAnchor == 2 -> Alignment.BottomStart
                            else -> Alignment.TopStart
                        }
                        val vVertAlign = when (el.verticalAnchor) {
                            1 -> Alignment.CenterVertically
                            2 -> Alignment.Bottom
                            else -> Alignment.Top
                        }
                        // Separate visual shape box (clipped to geometry) from unclipped text overlay -> ZERO side/bottom text cutting!
                        Box(elemMod, contentAlignment = vAlign) {
                            if (hasVisualBox) {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .clip(shapeGeom)
                                        .then(
                                            if (el.fillColorArgb != null) Modifier.background(Color(el.fillColorArgb), shapeGeom)
                                            else Modifier
                                        )
                                        .then(
                                            if (el.fillGradientColors.size >= 2) {
                                                val gCols = el.fillGradientColors.map { Color(it) }
                                                val rad = Math.toRadians(el.fillGradientAngleDeg.toDouble())
                                                val dx = kotlin.math.cos(rad).toFloat()
                                                val dy = kotlin.math.sin(rad).toFloat()
                                                Modifier.drawBehind {
                                                    val cx = size.width * 0.5f; val cy = size.height * 0.5f
                                                    val len = kotlin.math.hypot(size.width.toDouble(), size.height.toDouble()).toFloat() * 0.5f
                                                    drawRect(
                                                        Brush.linearGradient(
                                                            colors = gCols,
                                                            start = androidx.compose.ui.geometry.Offset(cx - dx * len, cy - dy * len),
                                                            end = androidx.compose.ui.geometry.Offset(cx + dx * len, cy + dy * len)
                                                        )
                                                    )
                                                }
                                            } else Modifier
                                        )
                                        .then(
                                            if (el.strokeColorArgb != null && el.strokeWidthPt > 0f) {
                                                Modifier.border((el.strokeWidthPt * dpPerPt).coerceAtLeast(0.6f).dp, Color(el.strokeColorArgb), shapeGeom)
                                            } else Modifier
                                        )
                                ) {
                                    if (fImg != null) {
                                        Image(
                                            bitmap = fImg.asImageBitmap(),
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                            }
                            if (el.paragraphs.isNotEmpty()) {
                                val firstAlign = el.paragraphs.firstOrNull()?.align ?: 0
                                val hWrapAlign = when (firstAlign) {
                                    1 -> Alignment.CenterHorizontally
                                    2 -> Alignment.End
                                    else -> Alignment.Start
                                }
                                val textContainerMod = Modifier
                                    .then(
                                        if (el.noWrap) Modifier.wrapContentWidth(align = hWrapAlign, unbounded = true)
                                        else Modifier.fillMaxWidth()
                                    )
                                    .wrapContentHeight(align = vVertAlign, unbounded = true)
                                    .then(
                                        if (el.textVertRotDeg != 0f) Modifier.graphicsLayer { rotationZ = el.textVertRotDeg }
                                        else Modifier
                                    )
                                    .padding(
                                        start = (el.insetLeftPt * dpPerPt).coerceAtLeast(0f).dp,
                                        top = (el.insetTopPt * dpPerPt).coerceAtLeast(0f).dp,
                                        end = (el.insetRightPt * dpPerPt).coerceAtLeast(0f).dp,
                                        bottom = (el.insetBottomPt * dpPerPt).coerceAtLeast(0f).dp
                                    )
                                Column(textContainerMod) {
                                    el.paragraphs.forEachIndexed { pIdx, para ->
                                        val textAlign = when (para.align) {
                                            1 -> TextAlign.Center
                                            2 -> TextAlign.End
                                            3 -> TextAlign.Justify
                                            else -> TextAlign.Start
                                        }
                                        val maxRunPt = para.runs.mapNotNull { it.fontSizePt }.maxOrNull() ?: 16f
                                        val firstRun = para.runs.firstOrNull()
                                        val (_, firstIsEmbed) = resolvePptFontFamily(
                                            firstRun?.fontFamily ?: PptxAccurateEngine.FONT_STYLE_SANS,
                                            firstRun?.fontName,
                                            slide.embeddedFonts
                                        )
                                        val baseMetricK = if (firstIsEmbed) 1.0f else 0.96f
                                        val baseSp = with(density) { (maxRunPt * baseMetricK * dpPerPt).coerceIn(4.5f, 76f).dp.toSp() }
                                        val hasBullet = !para.bulletChar.isNullOrBlank()
                                        val ann = remember(para, dpPerPt, shapeDefaultInk, slide.embeddedFonts) {
                                            buildAnnotatedString {
                                                para.runs.forEach { run ->
                                                    val (ff, isEmbed) = resolvePptFontFamily(run.fontFamily, run.fontName, slide.embeddedFonts)
                                                    val metricK = if (isEmbed) 1.0f else 0.96f
                                                    val rawPt = run.fontSizePt ?: maxRunPt
                                                    val rPt = (if (run.baselineShift != 0) rawPt * 0.72f else rawPt) * metricK
                                                    val rSp = with(density) { (rPt * dpPerPt).coerceIn(4.5f, 76f).dp.toSp() }
                                                    val dec = when {
                                                        run.underline && run.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                                                        run.underline -> TextDecoration.Underline
                                                        run.strike -> TextDecoration.LineThrough
                                                        else -> TextDecoration.None
                                                    }
                                                    val lsSp = if (run.letterSpacingPt != 0f) {
                                                        with(density) { (run.letterSpacingPt * dpPerPt).dp.toSp() }
                                                    } else androidx.compose.ui.unit.TextUnit.Unspecified
                                                    val bShift = when (run.baselineShift) {
                                                        1 -> BaselineShift.Superscript
                                                        -1 -> BaselineShift.Subscript
                                                        else -> BaselineShift.None
                                                    }
                                                    val fw = when {
                                                        run.bold -> FontWeight.Bold
                                                        run.fontFamily == PptxAccurateEngine.FONT_STYLE_SERIF_LIGHT ||
                                                            run.fontFamily == PptxAccurateEngine.FONT_STYLE_LIGHT -> FontWeight.Light
                                                        run.fontFamily == PptxAccurateEngine.FONT_STYLE_MEDIUM -> FontWeight.Medium
                                                        run.fontFamily == PptxAccurateEngine.FONT_STYLE_BLACK -> FontWeight.Black
                                                        else -> FontWeight.Normal
                                                    }
                                                    pushStyle(
                                                        SpanStyle(
                                                            color = run.colorArgb?.let { Color(it) } ?: shapeDefaultInk,
                                                            fontSize = rSp,
                                                            fontWeight = fw,
                                                            fontStyle = if (run.italic) FontStyle.Italic else FontStyle.Normal,
                                                            fontFamily = ff,
                                                            textDecoration = dec,
                                                            background = run.highlightArgb?.let { Color(it) } ?: Color.Unspecified,
                                                            letterSpacing = lsSp,
                                                            baselineShift = bShift
                                                        )
                                                    )
                                                    append(if (run.allCaps) run.text.uppercase(Locale.getDefault()) else run.text)
                                                    pop()
                                                }
                                            }
                                        }
                                        val hangingPt = if (hasBullet) {
                                            if (para.indentPt < -2f) -para.indentPt else (maxRunPt * 0.85f).coerceIn(8f, 22f)
                                        } else 0f
                                        val baseLeftPt = if (hasBullet) {
                                            (para.marLPt + para.indentPt).coerceAtLeast(if (para.marLPt <= 0f) para.level * 12f else 0f)
                                        } else {
                                            para.marLPt + if (para.marLPt <= 0f) para.level * 12f else 0f
                                        }
                                        val leftPadDp = (baseLeftPt * dpPerPt).coerceIn(0f, (wDp.value * 0.42f).coerceAtLeast(0f)).dp
                                        val rightPadDp = (para.marRPt * dpPerPt).coerceIn(0f, (wDp.value * 0.35f).coerceAtLeast(0f)).dp
                                        val firstLineSp = if (!hasBullet && para.indentPt > 1f) {
                                            with(density) { (para.indentPt * dpPerPt).dp.toSp() }
                                        } else androidx.compose.ui.unit.TextUnit.Unspecified
                                        val paraStyle = TextStyle(
                                            color = shapeDefaultInk,
                                            fontSize = baseSp,
                                            lineHeight = baseSp * para.lineHeightMult,
                                            textAlign = textAlign,
                                            textIndent = if (firstLineSp != androidx.compose.ui.unit.TextUnit.Unspecified) TextIndent(firstLine = firstLineSp) else TextIndent.None,
                                            platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false)
                                        )
                                        val paraPadMod = Modifier.padding(
                                            start = leftPadDp,
                                            end = rightPadDp,
                                            top = if (pIdx > 0) (para.spaceBeforePt * dpPerPt).dp else 0.dp,
                                            bottom = (para.spaceAfterPt * dpPerPt).dp
                                        )
                                        if (hasBullet && !el.noWrap) {
                                            val bSp = with(density) { ((firstRun?.fontSizePt ?: maxRunPt) * baseMetricK * dpPerPt).coerceIn(4.5f, 76f).dp.toSp() }
                                            val bCol = para.bulletColorArgb?.let { Color(it) } ?: firstRun?.colorArgb?.let { Color(it) } ?: shapeDefaultInk
                                            Row(
                                                Modifier.fillMaxWidth().then(paraPadMod),
                                                verticalAlignment = Alignment.Top
                                            ) {
                                                Text(
                                                    text = para.bulletChar.orEmpty(),
                                                    color = bCol,
                                                    fontSize = bSp,
                                                    lineHeight = baseSp * para.lineHeightMult,
                                                    fontWeight = if (firstRun?.bold == true) FontWeight.Bold else FontWeight.Normal,
                                                    modifier = Modifier.widthIn(min = (hangingPt * dpPerPt).coerceAtLeast(6f).dp)
                                                )
                                                GlowingFindText(
                                                    text = ann,
                                                    query = query,
                                                    activeLocalIndex = -1,
                                                    dark = !shapeIsLight,
                                                    softWrap = true,
                                                    overflow = TextOverflow.Visible,
                                                    style = paraStyle,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                        } else {
                                            GlowingFindText(
                                                text = ann,
                                                query = query,
                                                activeLocalIndex = -1,
                                                dark = !shapeIsLight,
                                                softWrap = !el.noWrap,
                                                overflow = TextOverflow.Visible,
                                                style = paraStyle,
                                                modifier = (if (el.noWrap) Modifier else Modifier.fillMaxWidth()).then(paraPadMod)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlideVisualCanvas(
    slide: SlideData,
    accent: Color,
    dark: Boolean,
    fontScale: Float = 1f,
    fullscreen: Boolean = false,
    query: String = "",
    activeMatch: SlideMatchLoc? = null,
    onOpenImage: ((Bitmap) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val bgColor = remember(slide.bgColorArgb, dark) {
        val raw = slide.bgColorArgb
        if (raw != null) Color(raw)
        else if (dark) Color(0xFF141827) else Color(0xFFFFFFFF)
    }
    val lightCanvas = remember(slide.bgColorArgb, dark) {
        val raw = slide.bgColorArgb
        if (raw != null) isLightArgb(raw) else !dark
    }
    val canvasDark = !lightCanvas
    val pal = FindGlowPalette.of(canvasDark)
    val primaryInk = if (lightCanvas) Color(0xFF111521) else Color(0xFFF4F7FC)
    val secondaryInk = if (lightCanvas) Color(0xFF475569) else Color(0xFFA9B4C9)
    val borderCol = when {
        activeMatch != null -> pal.activeRim
        lightCanvas -> Color(0xFF0F172A).copy(alpha = 0.14f)
        else -> Color.White.copy(alpha = 0.14f)
    }

    // 100% Coordinate-Accurate PowerPoint Canvas when positioned elements are available!
    if (slide.elements.isNotEmpty()) {
        AccuratePositionedSlideCanvas(
            slide = slide,
            dark = dark,
            fullscreen = fullscreen,
            query = query,
            activeMatch = activeMatch,
            onOpenImage = onOpenImage,
            modifier = modifier
        )
        return
    }

    val validImages = remember(slide.images) { slide.images.filter { !it.isRecycled } }
    val hasText = slide.title.isNotBlank() || slide.subtitle.isNotBlank() || slide.bullets.isNotEmpty() || slide.tables.isNotEmpty() || slide.richTables.isNotEmpty()
    val isImageOnly = validImages.isNotEmpty() && !hasText
    val slideScale = fontScale * (if (fullscreen) 1.18f else 1.0f)

    val fallbackAspect = (slide.widthPt / slide.heightPt.coerceAtLeast(1f)).coerceIn(0.6f, 2.5f)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .then(
                if (fullscreen) Modifier.fillMaxSize()
                else Modifier.heightIn(min = 210.dp).aspectRatio(fallbackAspect, matchHeightConstraintsFirst = false)
            )
            .clip(RectangleShape)
            .background(bgColor)
            .border(0.75.dp, borderCol, RectangleShape)
    ) {
        val isWide = maxWidth >= 520.dp
        val scrollMod = if (fullscreen) Modifier.fillMaxSize().verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth()

        if (isImageOnly) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(if (fullscreen) Modifier.fillMaxSize() else Modifier.aspectRatio(16f / 9f))
                    .padding(if (fullscreen) 8.dp else 6.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (validImages.size == 1) {
                    Image(
                        bitmap = validImages[0].asImageBitmap(),
                        contentDescription = "Slide ${slide.number}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(10.dp))
                            .then(if (onOpenImage != null) Modifier.clickableHaptic { onOpenImage(validImages[0]) } else Modifier)
                    )
                } else {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        validImages.take(3).forEach { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Slide ${slide.number}",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(10.dp))
                                    .then(if (onOpenImage != null) Modifier.clickableHaptic { onOpenImage(bmp) } else Modifier)
                            )
                        }
                    }
                }
            }
        } else if (slide.isCoverSlide && slide.tables.isEmpty() && slide.richTables.isEmpty()) {
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(5.dp).background(accent))
                Column(
                    scrollMod
                        .heightIn(min = if (fullscreen) 260.dp else 210.dp)
                        .padding(horizontal = if (fullscreen) 32.dp else 20.dp, vertical = if (fullscreen) 28.dp else 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    if (slide.title.isNotBlank()) {
                        val tBase = 21.5f
                        val titleAnn = remember(slide, slideScale, canvasDark, primaryInk) {
                            buildRichDocAnnotatedString(slide.titleSpans, slide.title, tBase, true, primaryInk, slideScale, canvasDark)
                        }
                        val tMax = slide.titleSpans.mapNotNull { it.fontSizeSp }.maxOrNull()?.coerceAtLeast(tBase) ?: tBase
                        GlowingFindText(
                            text = titleAnn,
                            query = query,
                            activeLocalIndex = if (activeMatch?.field == 0) activeMatch.localOcc else -1,
                            dark = canvasDark,
                            style = TextStyle(
                                color = primaryInk,
                                fontSize = (tBase * slideScale).sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = resolveDocFontFamily(slide.titleSpans.firstOrNull()?.fontFamily ?: RichOfficeParser.FONT_SANS),
                                lineHeight = (tMax * slideScale * 1.28f).sp,
                                textAlign = if (slide.titleAlign != 0) docAlignFromInt(slide.titleAlign) else TextAlign.Center
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.width(52.dp).height(3.dp).clip(Capsule).background(accent))
                    if (slide.subtitle.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        val sBase = 14.5f
                        val subAnn = remember(slide, slideScale, canvasDark, secondaryInk) {
                            buildRichDocAnnotatedString(slide.subtitleSpans, slide.subtitle, sBase, false, secondaryInk, slideScale, canvasDark)
                        }
                        GlowingFindText(
                            text = subAnn,
                            query = query,
                            activeLocalIndex = if (activeMatch?.field == 1) activeMatch.localOcc else -1,
                            dark = canvasDark,
                            style = TextStyle(
                                color = secondaryInk,
                                fontSize = (sBase * slideScale).sp,
                                fontWeight = FontWeight.Medium,
                                fontFamily = resolveDocFontFamily(slide.subtitleSpans.firstOrNull()?.fontFamily ?: RichOfficeParser.FONT_SANS),
                                lineHeight = (sBase * slideScale * 1.38f).sp,
                                textAlign = if (slide.subtitleAlign != 0) docAlignFromInt(slide.subtitleAlign) else TextAlign.Center
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (slide.bullets.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        slide.bullets.forEachIndexed { bIdx, b ->
                            val bBase = 13.5f
                            val bAnn = remember(b, slideScale, canvasDark, secondaryInk) {
                                buildRichDocAnnotatedString(b.spans, b.text, bBase, false, secondaryInk, slideScale, canvasDark)
                            }
                            GlowingFindText(
                                text = bAnn,
                                query = query,
                                activeLocalIndex = if (activeMatch?.field == 2 && activeMatch.itemIdx == bIdx) activeMatch.localOcc else -1,
                                dark = canvasDark,
                                style = TextStyle(
                                    color = secondaryInk,
                                    fontSize = (bBase * slideScale).sp,
                                    fontFamily = resolveDocFontFamily(b.spans.firstOrNull()?.fontFamily ?: RichOfficeParser.FONT_SANS),
                                    lineHeight = (bBase * slideScale * b.lineHeightMult.coerceIn(1.2f, 1.85f)).sp,
                                    textAlign = if (b.alignment != 0) docAlignFromInt(b.alignment) else TextAlign.Center
                                ),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                            )
                        }
                    }
                    if (validImages.isNotEmpty()) {
                        Spacer(Modifier.height(14.dp))
                        SlideImagesStrip(validImages, maxHeight = if (fullscreen) 220.dp else 170.dp, onOpenImage = onOpenImage)
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(3.5.dp).background(accent.copy(alpha = 0.85f)))
                Column(
                    scrollMod.padding(
                        horizontal = if (fullscreen) 24.dp else 16.dp,
                        vertical = if (fullscreen) 20.dp else 15.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (slide.title.isNotBlank()) {
                        val tBase = 18.5f
                        val titleAnn = remember(slide, slideScale, canvasDark, primaryInk) {
                            buildRichDocAnnotatedString(slide.titleSpans, slide.title, tBase, true, primaryInk, slideScale, canvasDark)
                        }
                        val tMax = slide.titleSpans.mapNotNull { it.fontSizeSp }.maxOrNull()?.coerceAtLeast(tBase) ?: tBase
                        GlowingFindText(
                            text = titleAnn,
                            query = query,
                            activeLocalIndex = if (activeMatch?.field == 0) activeMatch.localOcc else -1,
                            dark = canvasDark,
                            style = TextStyle(
                                color = primaryInk,
                                fontSize = (tBase * slideScale).sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = resolveDocFontFamily(slide.titleSpans.firstOrNull()?.fontFamily ?: RichOfficeParser.FONT_SANS),
                                lineHeight = (tMax * slideScale * 1.28f).sp,
                                textAlign = docAlignFromInt(slide.titleAlign)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Box(Modifier.fillMaxWidth().height(1.dp).background(accent.copy(alpha = 0.28f)))
                    }
                    if (slide.subtitle.isNotBlank()) {
                        val sBase = 13.5f
                        val subAnn = remember(slide, slideScale, canvasDark, secondaryInk) {
                            buildRichDocAnnotatedString(slide.subtitleSpans, slide.subtitle, sBase, false, secondaryInk, slideScale, canvasDark)
                        }
                        GlowingFindText(
                            text = subAnn,
                            query = query,
                            activeLocalIndex = if (activeMatch?.field == 1) activeMatch.localOcc else -1,
                            dark = canvasDark,
                            style = TextStyle(
                                color = secondaryInk,
                                fontSize = (sBase * slideScale).sp,
                                fontWeight = FontWeight.Medium,
                                fontFamily = resolveDocFontFamily(slide.subtitleSpans.firstOrNull()?.fontFamily ?: RichOfficeParser.FONT_SANS),
                                lineHeight = (sBase * slideScale * 1.38f).sp,
                                textAlign = docAlignFromInt(slide.subtitleAlign)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    val bodyBaseSp = 14f

                    if (isWide && validImages.isNotEmpty() && slide.bullets.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Column(Modifier.weight(1.15f)) {
                                SlideBulletList(slide.bullets, accent, primaryInk, bodyBaseSp, slideScale, canvasDark, query, activeMatch)
                            }
                            Column(Modifier.weight(0.85f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SlideImagesStrip(validImages, maxHeight = if (fullscreen) 260.dp else 180.dp, onOpenImage = onOpenImage)
                            }
                        }
                    } else {
                        if (validImages.isNotEmpty()) {
                            SlideImagesStrip(validImages, maxHeight = if (fullscreen) 260.dp else 210.dp, onOpenImage = onOpenImage)
                        }
                        if (slide.bullets.isNotEmpty()) {
                            Column(Modifier.fillMaxWidth()) {
                                SlideBulletList(slide.bullets, accent, primaryInk, bodyBaseSp, slideScale, canvasDark, query, activeMatch)
                            }
                        }
                    }

                    val tableCount = maxOf(slide.tables.size, slide.richTables.size)
                    for (tIdx in 0 until tableCount) {
                        val activeCell = if (activeMatch?.field == 3 && activeMatch.itemIdx == tIdx) {
                            Triple(activeMatch.rowIdx, activeMatch.colIdx, activeMatch.localOcc)
                        } else null
                        DocTableView(
                            rows = slide.tables.getOrElse(tIdx) { emptyList() },
                            richRows = slide.richTables.getOrElse(tIdx) { emptyList() },
                            fontScale = fontScale * (if (fullscreen) 1.05f else 0.94f),
                            accent = accent,
                            ink = primaryInk,
                            dark = canvasDark,
                            query = query,
                            activeCellMatch = activeCell
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SlideBulletList(
    bullets: List<SlideBullet>,
    accent: Color,
    ink: Color,
    baseSp: Float,
    slideScale: Float,
    dark: Boolean = true,
    query: String = "",
    activeMatch: SlideMatchLoc? = null
) {
    bullets.forEachIndexed { bIdx, b ->
        val indent = (b.level.coerceIn(0, 3) * 14).dp
        val showMarker = b.bulletChar != ""
        val glyph = when {
            !b.bulletChar.isNullOrEmpty() -> b.bulletChar
            b.level == 0 -> "•"
            b.level == 1 -> "◦"
            else -> "–"
        }
        val bInk = ink.copy(alpha = if (b.level == 0) 0.94f else 0.84f)
        val bMaxSp = b.spans.mapNotNull { it.fontSizeSp }.maxOrNull()?.coerceAtLeast(baseSp) ?: baseSp
        val bFontSize = (baseSp * slideScale).sp
        val bLineHeight = (bMaxSp * slideScale * b.lineHeightMult.coerceIn(1.2f, 1.95f)).sp
        val bAnn = remember(b, slideScale, dark, bInk) {
            buildRichDocAnnotatedString(b.spans, b.text, baseSp, false, bInk, slideScale, dark)
        }
        val bFam = resolveDocFontFamily(b.spans.firstOrNull()?.fontFamily ?: RichOfficeParser.FONT_SANS)
        val padTop = b.spaceBeforeDp.coerceIn(0f, 18f).dp
        val padBot = b.spaceAfterDp.coerceIn(2f, 18f).dp

        Row(Modifier.fillMaxWidth().padding(start = indent, top = padTop, bottom = padBot)) {
            if (showMarker) {
                Text(
                    glyph,
                    color = if (b.level == 0) accent else ink.copy(alpha = 0.55f),
                    fontSize = bFontSize,
                    fontWeight = FontWeight.Bold,
                    fontFamily = bFam,
                    lineHeight = bLineHeight,
                    modifier = Modifier.padding(end = 8.dp)
                )
            }
            GlowingFindText(
                text = bAnn,
                query = query,
                activeLocalIndex = if (activeMatch?.field == 2 && activeMatch.itemIdx == bIdx) activeMatch.localOcc else -1,
                dark = dark,
                style = TextStyle(
                    color = bInk,
                    fontSize = bFontSize,
                    fontFamily = bFam,
                    lineHeight = bLineHeight,
                    textAlign = docAlignFromInt(b.alignment)
                ),
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SlideImagesStrip(
    images: List<Bitmap>,
    maxHeight: androidx.compose.ui.unit.Dp,
    onOpenImage: ((Bitmap) -> Unit)?
) {
    if (images.size == 1) {
        val bmp = images[0]
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color.White.copy(alpha = 0.06f))
                .border(0.75.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                .then(if (onOpenImage != null) Modifier.clickableHaptic { onOpenImage(bmp) } else Modifier),
            contentAlignment = Alignment.Center
        ) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Slide image",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp, max = maxHeight)
            )
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            images.take(3).forEach { bmp ->
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.06f))
                        .border(0.75.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                        .then(if (onOpenImage != null) Modifier.clickableHaptic { onOpenImage(bmp) } else Modifier),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Slide image",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp, max = maxHeight)
                    )
                }
            }
        }
    }
}

@Composable
private fun EmbeddedImageLightbox(
    bitmap: Bitmap,
    accent: Color,
    onDismiss: () -> Unit
) {
    val zoomState = rememberViewerZoomState(bitmap, maxZoom = 6f)

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xEE05070D))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        ViewerZoomBox(
            state = zoomState,
            doubleTapZoom = 2.5f,
            showResetPill = false,
            onSingleTap = { _, _ -> if (!zoomState.isZoomed) onDismiss() }
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Zoomed image",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().padding(14.dp)
            )
        }
        Row(
            Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (zoomState.isZoomed) {
                Box(Modifier.clip(CircleShape).background(Color(0xCC161B29), CircleShape)) {
                    GlassIconButton(AppleIcons.FitScreen, "Reset zoom", onClick = { zoomState.reset() }, tint = accent, size = 42.dp, iconSize = 18.dp, filled = false)
                }
            }
            Box(Modifier.clip(CircleShape).background(Color(0xCC161B29), CircleShape)) {
                GlassIconButton(AppleIcons.Close, "Close image", onClick = onDismiss, tint = Color.White, size = 42.dp, iconSize = 19.dp, filled = false)
            }
        }
    }
}

@Composable
private fun PptxViewerBody(
    rf: ResolvedFile,
    topPad: androidx.compose.ui.unit.Dp,
    initialSlide: Int = 0,
    query: String,
    findStepSeq: Int,
    findStepDir: Int,
    hideBottomBar: Boolean = false,
    fontScale: Float,
    accent: Color,
    dark: Boolean,
    notesOpen: Boolean = false,
    onNotesOpenChange: (Boolean) -> Unit = {},
    onHasNotesChanged: (Boolean) -> Unit = {},
    onFindResult: (Int, Int) -> Unit,
    onCurrentSlideChanged: (Int) -> Unit = {},
    onOpenImage: (Bitmap) -> Unit
) {
    val ctx = LocalContext.current
    val scrollBridge = LocalViewerScrollBridge.current
    val initialCached = remember(rf.localFile.absolutePath) { FileViewerEngine.peekCachedSlides(rf.localFile) }
    var slides by remember(rf.localFile.absolutePath) { mutableStateOf<List<SlideData>?>(initialCached) }
    LaunchedEffect(rf.localFile.absolutePath) {
        if (slides == null) {
            val full = withContext(Dispatchers.IO) {
                FileViewerEngine.parsePptxProgressive(rf.localFile, ctx.cacheDir) { batch ->
                    if (batch.isNotEmpty()) {
                        slides = batch
                    }
                }
            }
            slides = full
        }
    }
    DisposableEffect(rf.localFile.absolutePath) {
        onDispose { PptxMediaLoader.closeZipIfMatching(rf.localFile.absolutePath) }
    }
    val list = slides
    if (list == null) {
        // Silent instant slide frame (replaced in ~15-30ms by real Slide 1 with zero loading text)
        Column(
            Modifier.fillMaxSize().padding(start = 6.dp, end = 6.dp, top = topPad),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(if (dark) Color(0xFF161A26) else Color.White)
                    .border(0.75.dp, if (dark) Color.White.copy(alpha = 0.10f) else Color(0xFF0F172A).copy(alpha = 0.08f), RectangleShape)
            )
        }
        return
    }
    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(top = topPad), contentAlignment = Alignment.Center) {
            EmptyState(AppleIcons.Slides, "No slides found", "Try 'Open with another app' from the menu.")
        }
        return
    }

    val slideMatches = remember(list, query) {
        if (query.isBlank()) emptyList()
        else {
            val out = ArrayList<SlideMatchLoc>()
            list.forEachIndexed { sIdx, sl ->
                if (out.size >= 600) return@forEachIndexed
                repeat(findAllMatchRanges(sl.title, query).size) { k -> out.add(SlideMatchLoc(sIdx, 0, localOcc = k)) }
                repeat(findAllMatchRanges(sl.subtitle, query).size) { k -> out.add(SlideMatchLoc(sIdx, 1, localOcc = k)) }
                sl.bullets.forEachIndexed { bIdx, b ->
                    repeat(findAllMatchRanges(b.text, query).size) { k -> out.add(SlideMatchLoc(sIdx, 2, itemIdx = bIdx, localOcc = k)) }
                }
                sl.tables.forEachIndexed { tIdx, tbl ->
                    tbl.forEachIndexed { rIdx, row ->
                        row.forEachIndexed { cIdx, cell ->
                            repeat(findAllMatchRanges(cell, query).size) { k ->
                                out.add(SlideMatchLoc(sIdx, 3, itemIdx = tIdx, rowIdx = rIdx, colIdx = cIdx, localOcc = k))
                            }
                        }
                    }
                }
                repeat(findAllMatchRanges(sl.notes, query).size) { k -> out.add(SlideMatchLoc(sIdx, 4, localOcc = k)) }
            }
            out
        }
    }
    val totalMatches = slideMatches.size
    var activeIdx by remember(list, query) { mutableIntStateOf(0) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialSlide.coerceIn(0, list.lastIndex))
    val zoomState = rememberViewerZoomState(rf.localFile.absolutePath, maxZoom = 5f)
    RegisterLazyListForScrollCapture(listState, isPdf = true)

    LaunchedEffect(totalMatches, activeIdx, query) {
        if (query.isBlank() || totalMatches == 0) onFindResult(0, 0)
        else onFindResult(activeIdx.coerceIn(0, totalMatches - 1), totalMatches)
    }
    LaunchedEffect(findStepSeq) {
        if (findStepSeq > 0 && totalMatches > 0) {
            activeIdx = ((activeIdx + (if (findStepDir >= 0) 1 else -1)) % totalMatches + totalMatches) % totalMatches
        }
    }
    val activeLoc = slideMatches.getOrNull(activeIdx.coerceIn(0, (totalMatches - 1).coerceAtLeast(0)))
    LaunchedEffect(activeLoc) {
        if (activeLoc != null) {
            listState.animateScrollToItem(activeLoc.slideIdx, scrollOffset = -60)
            if (activeLoc.field == 4) onNotesOpenChange(true)
        }
    }

    val curSlideIdx = listState.firstVisibleItemIndex.coerceIn(0, list.lastIndex)
    val curSlide = curSlideIdx + 1
    val curSlideData = list[curSlideIdx]
    val hasNotes = curSlideData.notes.isNotBlank()
    LaunchedEffect(curSlideIdx, hasNotes) {
        onCurrentSlideChanged(curSlideIdx)
        onHasNotesChanged(hasNotes)
        if (!hasNotes && notesOpen) onNotesOpenChange(false)
    }
    // Lookahead prefetch: decode current + next 2 slides' images on IO so scrolling is 120 FPS instant!
    LaunchedEffect(curSlideIdx, list.size) {
        withContext(Dispatchers.IO) {
            for (k in curSlideIdx..minOf(list.lastIndex, curSlideIdx + 2)) {
                PptxMediaLoader.prewarmSlide(list[k])
            }
        }
    }

    // Unified distraction-free PDF-style viewer: clean continuous slides with corner slide counter badge (no bottom pill!)
    Box(Modifier.fillMaxSize()) {
        ViewerZoomBox(
            state = zoomState,
            doubleTapZoom = 2.25f,
            pillBottomPadding = 18.dp
        ) {
            SelectionContainer {
                LazyColumn(
                    state = listState,
                    userScrollEnabled = !zoomState.isZoomed,
                    contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = topPad, bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(list, key = { _, sl -> sl.number }) { sIdx, sl ->
                        val slideActiveLoc = if (activeLoc != null && activeLoc.slideIdx == sIdx) activeLoc else null
                        Box(Modifier.fillMaxWidth()) {
                            SlideVisualCanvas(
                                slide = sl,
                                accent = accent,
                                dark = dark,
                                fontScale = fontScale,
                                fullscreen = false,
                                query = query,
                                activeMatch = slideActiveLoc,
                                onOpenImage = onOpenImage
                            )
                            // Compact corner slide number badge (exact same unified design & position as PDF!)
                            if (scrollBridge?.capturingScrollShot != true) {
                                Text(
                                    "${sl.number} / ${list.size}",
                                    color = Color.White,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(8.dp)
                                        .clip(Capsule)
                                        .background(Color.Black.copy(alpha = 0.58f), Capsule)
                                        .padding(horizontal = 8.dp, vertical = 2.5.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Floating Speaker Notes Card (toggled cleanly from the 3-dot menu when the slide has notes)
        AnimatedVisibility(
            visible = notesOpen && hasNotes && !hideBottomBar && scrollBridge?.capturingScrollShot != true,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .comfortableNavBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            enter = fadeIn(tween(150)) + slideInVertically { it / 3 },
            exit = fadeOut(tween(110)) + slideOutVertically { it / 3 }
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .widthIn(max = 520.dp)
                    .heightIn(max = 180.dp)
                    .liquidGlass(RoundedCornerShape(18.dp), 1.15f, 0.04f, reactive = false)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Slide $curSlide notes", color = accent, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    GlassIconButton(
                        AppleIcons.Close, "Close notes",
                        onClick = { onNotesOpenChange(false) },
                        size = 24.dp, iconSize = 14.dp, filled = false
                    )
                }
                Box(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    GlowingFindText(
                        text = AnnotatedString(curSlideData.notes),
                        query = query,
                        activeLocalIndex = if (activeLoc?.slideIdx == curSlideIdx && activeLoc.field == 4) activeLoc.localOcc else -1,
                        dark = dark,
                        style = TextStyle(color = TextPrimary, fontSize = (12.5f * fontScale).sp, lineHeight = (18f * fontScale).sp)
                    )
                }
            }
        }
    }
}

// ── 8. EPUB eBook Reader ─────────────────────────────────────────────────────

@Composable
private fun EpubViewerBody(
    rf: ResolvedFile,
    topPad: androidx.compose.ui.unit.Dp,
    dark: Boolean,
    query: String,
    findStepSeq: Int,
    findStepDir: Int,
    hideBottomBar: Boolean = false,
    fontScale: Float,
    accent: Color,
    onFindResult: (Int, Int) -> Unit
) {
    val accentHex = remember(accent) { String.format("#%06X", 0xFFFFFF and accent.toArgb()) }
    var chapters by remember(rf.localFile.absolutePath, dark) { mutableStateOf<List<EpubChapter>?>(null) }
    var curIdx by remember(rf.localFile.absolutePath) { mutableIntStateOf(0) }
    LaunchedEffect(rf.localFile.absolutePath, dark) {
        chapters = withContext(Dispatchers.IO) { FileViewerEngine.parseEpub(rf.localFile, dark, accentHex) }
    }
    val list = chapters
    if (list == null) {
        ViewerDelayedLoadingHint("Opening eBook…", topPad, if (dark) Color(0xFF10141F) else Color.White)
        return
    }
    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(top = topPad), contentAlignment = Alignment.Center) {
            EmptyState(AppleIcons.Book, "Couldn't read EPUB", "This eBook may be DRM-protected.")
        }
        return
    }
    val scrollBridge = LocalViewerScrollBridge.current
    val safeIdx = curIdx.coerceIn(0, list.lastIndex)
    val ch = list[safeIdx]
    Box(Modifier.fillMaxSize()) {
        HtmlWebViewerBody(
            html = ch.html,
            topPad = topPad,
            dark = dark,
            textZoomPct = (fontScale * 100).toInt().coerceIn(75, 200),
            query = query,
            findStepSeq = findStepSeq,
            findStepDir = findStepDir,
            onFindResult = onFindResult
        )
        if (!hideBottomBar && scrollBridge?.capturingScrollShot != true) {
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .comfortableNavBarsPadding()
                .padding(bottom = 14.dp, start = 16.dp, end = 16.dp)
                .liquidGlass(Capsule, 1.15f, 0.04f, reactive = false)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GlassIconButton(
                AppleIcons.ArrowBack, "Previous chapter",
                onClick = { if (safeIdx > 0) curIdx = safeIdx - 1 },
                enabled = safeIdx > 0, size = 34.dp, iconSize = 16.dp, filled = false
            )
            Column(Modifier.widthIn(max = 190.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(ch.title, color = TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Chapter ${safeIdx + 1} of ${list.size}", color = TextSecondary, fontSize = 10.5.sp)
            }
            GlassIconButton(
                AppleIcons.ArrowForward, "Next chapter",
                onClick = { if (safeIdx < list.lastIndex) curIdx = safeIdx + 1 },
                enabled = safeIdx < list.lastIndex, size = 34.dp, iconSize = 16.dp, filled = false
            )
        }
        }
    }
}

// ── 9. Archive / ZIP Explorer (Browse + Tap-to-Preview + Extract All) ────────

@Composable
private fun ArchiveViewerBody(
    rf: ResolvedFile,
    topPad: androidx.compose.ui.unit.Dp,
    query: String,
    findStepSeq: Int,
    findStepDir: Int,
    accent: Color,
    onFindResult: (Int, Int) -> Unit,
    onOpenEntry: (File) -> Unit,
    onToast: (String) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var nodes by remember(rf.localFile.absolutePath) { mutableStateOf<List<ArchiveNode>?>(null) }
    var currentPrefix by remember(rf.localFile.absolutePath) { mutableStateOf("") }
    var extracting by remember { mutableStateOf(false) }

    LaunchedEffect(rf.localFile.absolutePath) {
        nodes = withContext(Dispatchers.IO) { FileViewerEngine.listArchive(rf.localFile) }
    }
    val allNodes = nodes
    if (allNodes == null) {
        ViewerDelayedLoadingHint("Inspecting archive…", topPad)
        return
    }
    val totalUncompressed = remember(allNodes) { allNodes.sumOf { it.size } }
    val fileCount = remember(allNodes) { allNodes.count { !it.isDir } }

    // Build virtual directory listing for `currentPrefix` (or flat search when `query` is active)
    val visibleEntries = remember(allNodes, currentPrefix, query) {
        if (query.isNotBlank()) {
            allNodes.filter { !it.isDir && it.path.contains(query, true) }.take(250)
        } else {
            val dirs = LinkedHashSet<String>()
            val files = ArrayList<ArchiveNode>()
            for (n in allNodes) {
                val p = n.path.trimStart('/')
                if (!p.startsWith(currentPrefix)) continue
                val rest = p.removePrefix(currentPrefix).trimEnd('/')
                if (rest.isEmpty()) continue
                val slash = rest.indexOf('/')
                if (slash >= 0) {
                    dirs.add(rest.substring(0, slash))
                } else if (n.isDir) {
                    dirs.add(rest)
                } else {
                    files.add(n)
                }
            }
            val dirNodes = dirs.sorted().map { dName ->
                ArchiveNode(currentPrefix + dName + "/", dName, isDir = true, size = 0L, compressedSize = 0L, modifiedMs = 0L)
            }
            dirNodes + files.sortedBy { it.name.lowercase(Locale.US) }
        }
    }

    val dark = LocalPalette.current.dark
    val pal = FindGlowPalette.of(dark)
    val totalMatches = if (query.isBlank()) 0 else visibleEntries.size
    var activeIdx by remember(visibleEntries, query) { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    val scrollBridge = LocalViewerScrollBridge.current
    val zoomState = rememberViewerZoomState(rf.localFile.absolutePath, maxZoom = 3.5f)
    RegisterLazyListForScrollCapture(listState)

    LaunchedEffect(totalMatches, activeIdx, query) {
        if (query.isBlank() || totalMatches == 0) onFindResult(0, 0)
        else onFindResult(activeIdx.coerceIn(0, totalMatches - 1), totalMatches)
    }
    LaunchedEffect(findStepSeq) {
        if (findStepSeq > 0 && totalMatches > 0) {
            activeIdx = ((activeIdx + (if (findStepDir >= 0) 1 else -1)) % totalMatches + totalMatches) % totalMatches
        }
    }
    LaunchedEffect(activeIdx, totalMatches) {
        if (totalMatches > 0) listState.animateScrollToItem(activeIdx.coerceIn(0, visibleEntries.lastIndex))
    }

    BackHandler(enabled = currentPrefix.isNotEmpty() && query.isBlank()) {
        val trimmed = currentPrefix.trimEnd('/')
        currentPrefix = if ('/' in trimmed) trimmed.substringBeforeLast('/') + "/" else ""
    }

    Column(Modifier.fillMaxSize().padding(top = topPad)) {
        // Archive summary + Extract All bar
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .groupedSurface(VerticalCardShape, reactive = false)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (currentPrefix.isEmpty()) "Archive root" else "/${currentPrefix.trimEnd('/')}",
                    color = TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Text(
                    "$fileCount files · ${formatBytes(totalUncompressed)} unpacked",
                    color = TextSecondary, fontSize = 11.5.sp
                )
            }
            if (currentPrefix.isNotEmpty()) {
                ViewerMiniChip("Up", active = false, accent = accent) {
                    val trimmed = currentPrefix.trimEnd('/')
                    currentPrefix = if ('/' in trimmed) trimmed.substringBeforeLast('/') + "/" else ""
                }
                Spacer(Modifier.width(6.dp))
            }
            ViewerMiniChip(if (extracting) "Extracting…" else "Extract all", active = true, accent = accent) {
                if (extracting) return@ViewerMiniChip
                extracting = true
                scope.launch {
                    val (cnt, dest) = withContext(Dispatchers.IO) {
                        FileViewerEngine.extractArchiveAllToDownloads(ctx, rf.localFile, rf.displayName)
                    }
                    extracting = false
                    onToast(if (cnt > 0) "Extracted $cnt files to Downloads/AurexBrowser" else "Nothing extracted ($dest)")
                }
            }
        }

        ViewerZoomBox(
            state = zoomState,
            doubleTapZoom = 1.85f,
            pillBottomPadding = 20.dp,
            modifier = Modifier.weight(1f)
        ) {
            LazyColumn(
                state = listState,
                userScrollEnabled = !zoomState.isZoomed,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { coords ->
                        if (coords.isAttached) {
                            val r = coords.boundsInWindow()
                            scrollBridge?.updateActiveViewport(r.top.roundToInt(), r.bottom.roundToInt())
                        }
                    }
            ) {
            itemsIndexed(visibleEntries, key = { _, it -> it.path }) { idx, node ->
                val isCur = query.isNotBlank() && totalMatches > 0 && idx == activeIdx
                GlowPress(
                    onClick = {
                        if (node.isDir) {
                            currentPrefix = node.path
                        } else {
                            scope.launch {
                                val f = withContext(Dispatchers.IO) {
                                    FileViewerEngine.extractArchiveEntryToTemp(ctx, rf.localFile, node.path)
                                }
                                if (f != null) onOpenEntry(f) else onToast("Could not extract ${node.name}")
                            }
                        }
                    },
                    shape = VerticalCardShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .groupedSurface(VerticalCardShape, reactive = false)
                        .then(if (isCur) Modifier.border(1.3.dp, pal.activeRim, VerticalCardShape) else Modifier)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(36.dp)
                                .glassTile(RoundedCornerShape(11.dp), 0.16f, if (node.isDir) accent else TextSecondary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (node.isDir) AppleIcons.FolderZip else AppleIcons.Doc,
                                null,
                                tint = if (node.isDir) accent else TextPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            GlowingFindText(
                                text = AnnotatedString(node.name),
                                query = query,
                                activeLocalIndex = if (isCur) 0 else -1,
                                dark = dark,
                                style = TextStyle(color = TextPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (node.isDir) "Folder" else formatBytes(node.size),
                                color = TextSecondary, fontSize = 11.5.sp
                            )
                        }
                        Icon(AppleIcons.ChevronRight, null, tint = TextTertiary, modifier = Modifier.size(17.dp))
                    }
                }
            }
        }
        }
    }
}

// ── 10. APK Inspector & 1-Tap Installer ──────────────────────────────────────

@Composable
private fun ApkViewerBody(
    rf: ResolvedFile,
    topPad: androidx.compose.ui.unit.Dp,
    query: String,
    accent: Color,
    onMatchCount: (Int) -> Unit,
    onInstall: () -> Unit,
    onBrowseContents: () -> Unit,
    onCopy: (String, String) -> Unit
) {
    val ctx = LocalContext.current
    var info by remember(rf.localFile.absolutePath) { mutableStateOf<ApkDetails?>(null) }
    var parsed by remember(rf.localFile.absolutePath) { mutableStateOf(false) }

    LaunchedEffect(rf.localFile.absolutePath) {
        info = withContext(Dispatchers.IO) { FileViewerEngine.inspectApk(ctx, rf.localFile) }
        parsed = true
    }

    val listState = rememberLazyListState()
    RegisterLazyListForScrollCapture(listState)
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topPad, bottom = 36.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item(key = "apkHero") {
            Column(
                Modifier.fillMaxWidth().groupedSurface(CardShape, reactive = false).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val iconBmp = info?.icon
                    if (iconBmp != null && !iconBmp.isRecycled) {
                        Image(
                            bitmap = iconBmp.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.size(60.dp).clip(RoundedCornerShape(16.dp))
                        )
                    } else {
                        Box(
                            Modifier.size(60.dp).tintedGlass(RoundedCornerShape(16.dp), Good),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(AppleIcons.Android, null, tint = Color.White, modifier = Modifier.size(30.dp))
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            info?.appName ?: rf.displayName,
                            color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                        val pkg = info?.packageName.orEmpty()
                        if (pkg.isNotEmpty()) {
                            Text(pkg, color = TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        val ver = info?.let { "v${it.versionName} (${it.versionCode}) · ${formatBytes(rf.sizeBytes)}" }
                            ?: formatBytes(rf.sizeBytes)
                        Text(ver, color = accent, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassPillButton("Install APK", onClick = onInstall, icon = AppleIcons.Installer, accent = true, modifier = Modifier.weight(1f))
                    GlassPillButton("Browse ZIP", onClick = onBrowseContents, icon = AppleIcons.Archive)
                }
            }
        }
        val d = info
        if (d != null) {
            item(key = "apkMeta") {
                Column(
                    Modifier.fillMaxWidth().groupedSurface(CardShape, reactive = false).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Package info", color = TextPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                    ViewerInfoRow("Package ID", d.packageName) { onCopy(d.packageName, "Package ID copied") }
                    ViewerInfoRow("SDK Levels", "Min Android API ${d.minSdk} · Target API ${d.targetSdk}")
                }
            }
            item(key = "apkPerms") {
                Column(
                    Modifier.fillMaxWidth().groupedSurface(CardShape, reactive = false).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Permissions (${d.permissions.size}${if (d.sensitivePermissions.isNotEmpty()) " · ${d.sensitivePermissions.size} sensitive" else ""})",
                        color = TextPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold
                    )
                    val shownPerms = remember(d.permissions, query) {
                        if (query.isBlank()) d.permissions
                        else d.permissions.filter { it.contains(query, true) }
                    }
                    LaunchedEffect(shownPerms.size, query) {
                        onMatchCount(if (query.isBlank()) 0 else shownPerms.size)
                    }
                    if (shownPerms.isEmpty()) {
                        Text(
                            if (query.isBlank()) "No special permissions requested." else "No matching permissions.",
                            color = if (query.isBlank()) GoodText else TextTertiary,
                            fontSize = 13.sp
                        )
                    } else {
                        shownPerms.forEach { p ->
                            val isSens = p in d.sensitivePermissions
                            val shortName = p.substringAfterLast('.')
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background((if (isSens) Warn else TextPrimary).copy(alpha = if (isSens) 0.12f else 0.05f))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (isSens) AppleIcons.Shield else AppleIcons.Check,
                                    null,
                                    tint = if (isSens) WarnText else TextSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    shortName,
                                    color = if (isSens) WarnText else TextPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (isSens) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        } else if (parsed) {
            item(key = "apkFallback") {
                EmptyState(AppleIcons.Android, "APK metadata unavailable", "You can still install or inspect internal ZIP contents above.")
            }
        }
    }
}

// ── 11. Clean Fallback Card for Binary / Proprietary Formats ────────────────

@Composable
private fun GenericFileBody(
    rf: ResolvedFile,
    topPad: androidx.compose.ui.unit.Dp,
    accent: Color,
    onSaveCopy: () -> Unit,
    onShare: () -> Unit,
    onOpenExternal: () -> Unit
) {
    Box(
        Modifier
            .fillMaxSize()
            .padding(start = 20.dp, end = 20.dp, top = topPad, bottom = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .groupedSurface(CardShape, reactive = false)
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier.size(64.dp).tintedGlass(RoundedCornerShape(18.dp), accent),
                contentAlignment = Alignment.Center
            ) {
                Icon(AppleIcons.Doc, null, tint = Color.White, modifier = Modifier.size(30.dp))
            }
            Text(
                rf.displayName,
                color = TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "${rf.magicLabel} · ${formatBytes(rf.sizeBytes)}",
                color = TextSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            GlassPillButton(
                text = "Open with another app",
                icon = AppleIcons.OpenInBrowser,
                accent = true,
                onClick = onOpenExternal,
                modifier = Modifier.fillMaxWidth()
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassPillButton("Save copy", icon = AppleIcons.Download, onClick = onSaveCopy, modifier = Modifier.weight(1f))
                GlassPillButton("Share", icon = AppleIcons.Share, onClick = onShare, modifier = Modifier.weight(1f))
            }
        }
    }
}


// ── 12. Immersive Present Mode (Unified Zero-Button Fullscreen for PDF, PPT/PPTX/ODP, EPUB, CBZ) ──

private sealed class PresentPage {
    data class PdfPage(val pageIndex: Int, val isLandscape: Boolean) : PresentPage()
    data class Slide(val slide: SlideData) : PresentPage()
    data class ChapterPage(val title: String, val html: String) : PresentPage()
    data class ComicImagePage(val entryPath: String) : PresentPage()
}

@Composable
private fun PresentModeOverlay(
    rf: ResolvedFile,
    initialPage: Int,
    initialInvertPdf: Boolean = false,
    accent: Color,
    dark: Boolean,
    onExit: (lastPage: Int) -> Unit
) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val activity = ctx as? ComponentActivity
    val fvActivity = activity as? FileViewerActivity
    val zoomState = rememberViewerZoomState(rf.localFile.absolutePath, maxZoom = 5f)
    var latestPageIdx by remember(rf.localFile.absolutePath) { mutableIntStateOf(initialPage.coerceAtLeast(0)) }

    BackHandler(enabled = true) {
        onExit(latestPageIdx)
    }

    DisposableEffect(Unit) {
        val win = activity?.window
        fvActivity?.inPresentMode = true
        if (win != null) {
            win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            WindowCompat.getInsetsController(win, win.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            fvActivity?.inPresentMode = false
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (win != null) {
                win.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                WindowCompat.getInsetsController(win, win.decorView).show(WindowInsetsCompat.Type.statusBars())
                if (activity != null) {
                    SystemNavBarHelper.apply(
                        activity, dark, hideGesturePill = true,
                        windowBgArgb = if (dark) 0xFF10141F.toInt() else 0xFFFFFFFF.toInt()
                    )
                }
            }
        }
    }

    val pdfMutex = remember { Mutex() }
    var pdfPfd by remember(rf.localFile.absolutePath) { mutableStateOf<ParcelFileDescriptor?>(null) }
    var pdfRenderer by remember(rf.localFile.absolutePath) { mutableStateOf<PdfRenderer?>(null) }
    val instantPresentPages = remember(rf.localFile.absolutePath, rf.kind) {
        if (rf.kind == FileKind.PPTX) FileViewerEngine.peekCachedSlides(rf.localFile)?.map { PresentPage.Slide(it) } else null
    }
    var pages by remember(rf.localFile.absolutePath) { mutableStateOf<List<PresentPage>?>(instantPresentPages) }

    DisposableEffect(rf.localFile.absolutePath, rf.kind) {
        if (rf.kind == FileKind.PDF) {
            runCatching {
                val pfd = ParcelFileDescriptor.open(rf.localFile, ParcelFileDescriptor.MODE_READ_ONLY)
                val r = PdfRenderer(pfd)
                pdfPfd = pfd
                pdfRenderer = r
                val count = r.pageCount
                val list = ArrayList<PresentPage>(count)
                for (i in 0 until count) {
                    val isLand = runCatching {
                        r.openPage(i).use { pg -> pg.width > pg.height }
                    }.getOrDefault(false)
                    list.add(PresentPage.PdfPage(i, isLand))
                }
                pages = list
            }.onFailure {
                pages = emptyList()
            }
        }
        onDispose {
            runCatching { pdfRenderer?.close() }
            runCatching { pdfPfd?.close() }
            pdfRenderer = null
            pdfPfd = null
        }
    }

    LaunchedEffect(rf.localFile.absolutePath, rf.kind) {
        if (rf.kind == FileKind.PDF) return@LaunchedEffect
        if (pages != null) return@LaunchedEffect
        val accentHex = String.format("#%06X", 0xFFFFFF and accent.toArgb())
        pages = withContext(Dispatchers.IO) {
            when {
                rf.kind == FileKind.PPTX -> FileViewerEngine.parsePptx(rf.localFile, ctx.cacheDir).map { PresentPage.Slide(it) }
                rf.kind == FileKind.EPUB -> FileViewerEngine.parseEpub(rf.localFile, true, accentHex).map {
                    PresentPage.ChapterPage(it.title, it.html)
                }
                rf.kind == FileKind.ARCHIVE && rf.ext == "cbz" -> {
                    val imgExts = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif")
                    FileViewerEngine.listArchive(rf.localFile)
                        .filter { !it.isDir && it.name.substringAfterLast('.', "").lowercase(Locale.US) in imgExts }
                        .map { PresentPage.ComicImagePage(it.path) }
                }
                else -> emptyList()
            }
        }
    }

    val invertFilter = remember {
        ColorFilter.colorMatrix(
            androidx.compose.ui.graphics.ColorMatrix(
                floatArrayOf(
                    -1f, 0f, 0f, 0f, 255f,
                    0f, -1f, 0f, 0f, 255f,
                    0f, 0f, -1f, 0f, 255f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    val pageList = pages
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF06080F))
    ) {
        if (pageList == null) {
            ViewerDelayedLoadingHint("Preparing presentation…", topPad = 0.dp)
            return@Box
        }
        if (pageList.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(AppleIcons.Present, "Nothing to present", "Press Back to return to the file.")
            }
            return@Box
        }

        val safeInitial = initialPage.coerceIn(0, pageList.lastIndex)
        val pagerState = rememberPagerState(initialPage = safeInitial, pageCount = { pageList.size })
        val comicLandscapeMap = remember(rf.localFile.absolutePath) { mutableStateMapOf<Int, Boolean>() }

        val curIdx = pagerState.currentPage.coerceIn(0, pageList.lastIndex)
        val curPageIsLandscape = when (val pg = pageList[curIdx]) {
            is PresentPage.PdfPage -> pg.isLandscape
            is PresentPage.Slide -> pg.slide.widthPt > pg.slide.heightPt
            is PresentPage.ComicImagePage -> comicLandscapeMap[curIdx] == true
            is PresentPage.ChapterPage -> false
        }

        // Auto-match orientation to current page: landscape page -> landscape, portrait page -> portrait
        LaunchedEffect(curPageIsLandscape) {
            activity?.requestedOrientation = if (curPageIsLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            }
        }

        LaunchedEffect(curIdx) {
            latestPageIdx = curIdx
            zoomState.reset()
        }

        // Prewarm adjacent PPT/PPTX slides on IO so swiping / tapping feels 120 FPS instant
        LaunchedEffect(curIdx, pageList.size) {
            if (rf.kind == FileKind.PPTX) {
                withContext(Dispatchers.IO) {
                    for (k in (curIdx - 1).coerceAtLeast(0)..minOf(pageList.lastIndex, curIdx + 2)) {
                        (pageList[k] as? PresentPage.Slide)?.let { PptxMediaLoader.prewarmSlide(it.slide) }
                    }
                }
            }
        }

        fun handlePresentTap(pos: androidx.compose.ui.geometry.Offset, boxSize: androidx.compose.ui.unit.IntSize) {
            if (zoomState.isZoomed) return
            val w = boxSize.width.toFloat().coerceAtLeast(1f)
            when {
                pos.x < w * 0.45f -> {
                    if (pagerState.currentPage > 0) {
                        Haptics.fire(view, Hx.TICK)
                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                    }
                }
                pos.x > w * 0.55f -> {
                    if (pagerState.currentPage < pageList.lastIndex) {
                        Haptics.fire(view, Hx.TICK)
                        scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                    }
                }
            }
        }

        HorizontalPager(
            state = pagerState,
            userScrollEnabled = !zoomState.isZoomed,
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize()
        ) { pIdx ->
            when (val page = pageList[pIdx]) {
                is PresentPage.PdfPage -> {
                    var pageBmp by remember(rf.localFile.absolutePath, page.pageIndex) { mutableStateOf<Bitmap?>(null) }
                    LaunchedEffect(rf.localFile.absolutePath, page.pageIndex, pdfRenderer) {
                        val r = pdfRenderer ?: return@LaunchedEffect
                        pageBmp = withContext(Dispatchers.IO) {
                            pdfMutex.withLock {
                                runCatching {
                                    r.openPage(page.pageIndex).use { pg ->
                                        val maxSide = if (PerfTier.low) 1280f else 1920f
                                        val pw = pg.width.coerceAtLeast(1).toFloat()
                                        val ph = pg.height.coerceAtLeast(1).toFloat()
                                        val scale = maxSide / maxOf(pw, ph)
                                        val targetW = (pw * scale).roundToInt().coerceIn(240, 2400)
                                        val targetH = (ph * scale).roundToInt().coerceIn(240, 2400)
                                        Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888).also { out ->
                                            out.eraseColor(android.graphics.Color.WHITE)
                                            pg.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                        }
                                    }
                                }.getOrNull()
                            }
                        }
                    }
                    ViewerZoomBox(
                        state = zoomState,
                        doubleTapZoom = 2.25f,
                        showResetPill = false,
                        onSingleTap = ::handlePresentTap
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            val b = pageBmp
                            if (b != null && !b.isRecycled) {
                                Image(
                                    bitmap = b.asImageBitmap(),
                                    contentDescription = "Page ${page.pageIndex + 1}",
                                    contentScale = ContentScale.Fit,
                                    colorFilter = if (initialInvertPdf) invertFilter else null,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }

                is PresentPage.Slide -> {
                    ViewerZoomBox(
                        state = zoomState,
                        doubleTapZoom = 2.1f,
                        showResetPill = false,
                        onSingleTap = ::handlePresentTap
                    ) {
                        Box(
                            Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            SlideVisualCanvas(
                                slide = page.slide,
                                accent = accent,
                                dark = dark,
                                fontScale = 1f,
                                fullscreen = true,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }

                is PresentPage.ChapterPage -> {
                    HtmlWebViewerBody(html = page.html, topPad = 12.dp, dark = true, textZoomPct = 115)
                }

                is PresentPage.ComicImagePage -> {
                    var pageBmp by remember(rf.localFile.absolutePath, page.entryPath) { mutableStateOf<Bitmap?>(null) }
                    LaunchedEffect(rf.localFile.absolutePath, page.entryPath) {
                        val decoded = withContext(Dispatchers.IO) {
                            val tmp = FileViewerEngine.extractArchiveEntryToTemp(ctx, rf.localFile, page.entryPath)
                            val b = tmp?.let { FileViewerEngine.decodeImageBounded(it, if (PerfTier.low) 1280 else 2048) }
                            tmp?.let { runCatching { it.delete() } }
                            b
                        }
                        pageBmp = decoded
                        if (decoded != null) comicLandscapeMap[pIdx] = decoded.width > decoded.height
                    }
                    ViewerZoomBox(
                        state = zoomState,
                        doubleTapZoom = 2.25f,
                        showResetPill = false,
                        onSingleTap = ::handlePresentTap
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            val b = pageBmp
                            if (b != null && !b.isRecycled) {
                                Image(
                                    bitmap = b.asImageBitmap(),
                                    contentDescription = "Page ${pIdx + 1}",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }
            }
        }

        // Minimal, button-free page number pill (unified across PDF & PPT/PPTX)
        Text(
            "${curIdx + 1} / ${pageList.size}",
            color = Color.White.copy(alpha = 0.88f),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            style = TextStyle(fontFeatureSettings = "tnum"),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .windowInsetsPadding(WindowInsets.displayCutout)
                .padding(end = 14.dp, bottom = 14.dp)
                .clip(Capsule)
                .background(Color.Black.copy(alpha = 0.54f), Capsule)
                .border(0.6.dp, Color.White.copy(alpha = 0.16f), Capsule)
                .padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}
