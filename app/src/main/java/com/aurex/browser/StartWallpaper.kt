package com.aurex.browser

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Normalized crop rectangle in `0f..1f` source-image coordinates (exact 1:1 WYSIWYG crop). */
internal data class CropRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0.01f)
    val height: Float get() = (bottom - top).coerceAtLeast(0.01f)

    fun encode(): String = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", left, top, right, bottom)

    companion object {
        fun decode(raw: String?): CropRect? {
            if (raw.isNullOrBlank()) return null
            val p = raw.split(',')
            if (p.size != 4) return null
            val l = p[0].toFloatOrNull() ?: return null
            val t = p[1].toFloatOrNull() ?: return null
            val r = p[2].toFloatOrNull() ?: return null
            val b = p[3].toFloatOrNull() ?: return null
            if (l !in 0f..0.98f || t !in 0f..0.98f || r !in 0.02f..1f || b !in 0.02f..1f || r <= l || b <= t) {
                return null
            }
            return CropRect(l, t, r, b)
        }

        /** Largest centered crop rectangle inside `(imgW x imgH)` that matches [targetAspect] (`w / h`). */
        fun maxCentered(imgW: Float, imgH: Float, targetAspect: Float): CropRect {
            val safeW = imgW.coerceAtLeast(1f)
            val safeH = imgH.coerceAtLeast(1f)
            val imgAspect = safeW / safeH
            val wFrac: Float
            val hFrac: Float
            if (imgAspect > targetAspect) {
                hFrac = 1f
                wFrac = (targetAspect / imgAspect).coerceIn(0.08f, 1f)
            } else {
                wFrac = 1f
                hFrac = (imgAspect / targetAspect).coerceIn(0.08f, 1f)
            }
            val l = (1f - wFrac) * 0.5f
            val t = (1f - hFrac) * 0.5f
            return CropRect(l, t, l + wFrac, t + hFrac)
        }
    }
}

/**
 * Start Page custom wallpaper manager with separate Portrait and Landscape Gallery crops,
 * Gallery & public Image URL loading (SSRF-guarded), bounded memory decode, and adjustable dim scrim.
 */
internal object StartWallpaper {
    private const val PREF_ENABLED = "startWpOn"
    private const val PREF_DIM = "startWpDim"
    private const val PREF_PORT_RECT = "startWpPortRect"
    private const val PREF_LAND_RECT = "startWpLandRect"
    private const val FILE_SRC = "start_wp_src.jpg"
    private const val FILE_PORT = "start_wp_port.jpg"
    private const val FILE_LAND = "start_wp_land.jpg"
    private const val MAX_SRC_DIM = 2048
    private const val MAX_BYTES = 14 * 1024 * 1024

    var version by mutableIntStateOf(0)
        private set

    @Volatile private var portCache: ImageBitmap? = null
    @Volatile private var landCache: ImageBitmap? = null

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("liquid", Context.MODE_PRIVATE)
    private fun srcFile(ctx: Context) = File(ctx.applicationContext.filesDir, FILE_SRC)
    private fun portFile(ctx: Context) = File(ctx.applicationContext.filesDir, FILE_PORT)
    private fun landFile(ctx: Context) = File(ctx.applicationContext.filesDir, FILE_LAND)

    fun hasWallpaper(ctx: Context): Boolean =
        sp(ctx).getBoolean(PREF_ENABLED, false) && (portFile(ctx).isFile || landFile(ctx).isFile)

    fun dimAlpha(ctx: Context): Float = sp(ctx).getFloat(PREF_DIM, 0.28f).coerceIn(0f, 0.75f)

    fun savedPortRect(ctx: Context): CropRect? = CropRect.decode(sp(ctx).getString(PREF_PORT_RECT, null))
    fun savedLandRect(ctx: Context): CropRect? = CropRect.decode(sp(ctx).getString(PREF_LAND_RECT, null))

    /** Returns the cached portrait or landscape cropped wallpaper bitmap (or null if none). */
    fun loadForOrientation(ctx: Context, landscape: Boolean): ImageBitmap? {
        if (!sp(ctx).getBoolean(PREF_ENABLED, false)) return null
        if (landscape) landCache?.let { return it } else portCache?.let { return it }
        val primary = if (landscape) landFile(ctx) else portFile(ctx)
        val fallback = if (landscape) portFile(ctx) else landFile(ctx)
        val target = if (primary.isFile && primary.length() > 0L) primary else fallback
        if (!target.isFile || target.length() <= 0L) return null
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
            if (PerfTier.low) inSampleSize = 2
        }
        val bmp = runCatching { BitmapFactory.decodeFile(target.absolutePath, opts) }.getOrNull() ?: return null
        val ib = bmp.asImageBitmap()
        if (landscape) landCache = ib else portCache = ib
        return ib
    }

    fun loadSourceBitmap(ctx: Context): Bitmap? {
        val f = srcFile(ctx)
        if (!f.isFile || f.length() <= 0L) return null
        return runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
    }

    fun decodeFromUri(ctx: Context, uri: Uri): Bitmap? = runCatching {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { ins ->
            readBounded(ins, MAX_BYTES)
        } ?: return@runCatching null
        decodeBounded(bytes, MAX_SRC_DIM)
    }.getOrNull()

    fun downloadFromUrl(url: String): Bitmap? {
        val clean = url.trim()
        if (!isSafePublicHttpUrl(clean)) return null
        return runCatching {
            val req = Request.Builder()
                .url(clean)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
                .build()
            AurexHttp.shared.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val ct = resp.header("Content-Type").orEmpty().lowercase(Locale.US)
                if (ct.isNotEmpty() && !ct.startsWith("image/") && !ct.contains("octet-stream")) return@use null
                val ins = resp.body?.byteStream() ?: return@use null
                val bytes = readBounded(ins, MAX_BYTES) ?: return@use null
                decodeBounded(bytes, MAX_SRC_DIM)
            }
        }.getOrNull()
    }

    private fun readBounded(ins: java.io.InputStream, limit: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = ins.read(buf)
            if (n <= 0) break
            total += n
            if (total > limit) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    private fun decodeBounded(bytes: ByteArray, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim * 2 || bounds.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
        }) ?: return null
        val largest = max(raw.width, raw.height)
        if (largest <= maxDim) return raw
        val ratio = maxDim.toFloat() / largest.toFloat()
        val scaled = Bitmap.createScaledBitmap(
            raw,
            (raw.width * ratio).roundToInt().coerceAtLeast(1),
            (raw.height * ratio).roundToInt().coerceAtLeast(1),
            true
        )
        if (scaled !== raw) raw.recycle()
        return scaled
    }

    /** Rotates [src] 90 degrees clockwise (fast hardware-backed Matrix copy). */
    fun rotate90(src: Bitmap): Bitmap {
        val m = Matrix().apply { postRotate(90f) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    /** Renders the exact normalized [crop] region of [src] into `(outW x outH)` with high-quality filtering. */
    fun renderCropRect(src: Bitmap, crop: CropRect, outW: Int, outH: Int): Bitmap {
        val sx1 = (crop.left * src.width).roundToInt().coerceIn(0, src.width - 1)
        val sy1 = (crop.top * src.height).roundToInt().coerceIn(0, src.height - 1)
        val sx2 = (crop.right * src.width).roundToInt().coerceIn(sx1 + 1, src.width)
        val sy2 = (crop.bottom * src.height).roundToInt().coerceIn(sy1 + 1, src.height)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val srcRect = Rect(sx1, sy1, sx2, sy2)
        val dstRect = Rect(0, 0, outW, outH)
        canvas.drawBitmap(src, srcRect, dstRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return out
    }

    fun saveWallpapers(
        ctx: Context,
        src: Bitmap,
        portCrop: CropRect,
        portAspect: Float,
        landCrop: CropRect,
        landAspect: Float,
        dimAlpha: Float
    ): Boolean = runCatching {
        val portW = 1080
        val portH = (portW / portAspect.coerceIn(0.36f, 0.80f)).roundToInt().coerceIn(1280, 2600)
        val landH = 1080
        val landW = (landH * landAspect.coerceIn(1.25f, 2.78f)).roundToInt().coerceIn(1280, 2600)
        val portBmp = renderCropRect(src, portCrop, portW, portH)
        val landBmp = renderCropRect(src, landCrop, landW, landH)
        writeJpeg(srcFile(ctx), src, 92)
        writeJpeg(portFile(ctx), portBmp, 90)
        writeJpeg(landFile(ctx), landBmp, 90)
        portCache = portBmp.asImageBitmap()
        landCache = landBmp.asImageBitmap()
        sp(ctx).edit()
            .putBoolean(PREF_ENABLED, true)
            .putFloat(PREF_DIM, dimAlpha.coerceIn(0f, 0.75f))
            .putString(PREF_PORT_RECT, portCrop.encode())
            .putString(PREF_LAND_RECT, landCrop.encode())
            .apply()
        version++
        true
    }.getOrDefault(false)

    private fun writeJpeg(file: File, bmp: Bitmap, quality: Int) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
        }
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    fun trim() {
        portCache = null
        landCache = null
    }

    fun clear(ctx: Context) {
        portCache = null
        landCache = null
        runCatching { srcFile(ctx).delete() }
        runCatching { portFile(ctx).delete() }
        runCatching { landFile(ctx).delete() }
        sp(ctx).edit()
            .putBoolean(PREF_ENABLED, false)
            .remove(PREF_PORT_RECT)
            .remove(PREF_LAND_RECT)
            .apply()
        version++
    }
}

/**
 * Full-bleed Start Page wallpaper backdrop with automatic Portrait/Landscape crop switching
 * and adaptive dim scrim so glass tiles & labels remain effortless to read.
 */
@Composable
internal fun StartWallpaperBackground(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val ver = StartWallpaper.version
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val bmp = remember(ver, landscape) { StartWallpaper.loadForOrientation(ctx, landscape) }
    val dim = remember(ver) { StartWallpaper.dimAlpha(ctx) }
    if (bmp != null) {
        Box(modifier.fillMaxSize()) {
            Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (dim > 0.01f) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim)))
            }
        }
    }
}

/**
 * Full-screen Gallery-Style Fixed-Aspect-Ratio Wallpaper Cropper:
 *  - Shows the ENTIRE image with a dimmed outside mask, 3x3 rule-of-thirds grid, and 4 L-corner handles.
 *  - Drag inside the crop box to move; drag any corner handle to resize while strictly locking the
 *    exact phone screen aspect ratio (Portrait or Landscape); pinch with 2 fingers to zoom/pan naturally!
 *  - Supports picking from Gallery or loading any public HTTPS image URL.
 */
@Composable
internal fun WallpaperEditorModal(
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit
) {
    BackHandler(enabled = true) { onDismiss() }
    val ctx = LocalContext.current
    val style = LocalGlassStyle.current
    val scope = rememberCoroutineScope()
    val cfg = LocalConfiguration.current

    // Exact device screen aspect ratios for Portrait & Landscape so crop preview is 100% WYSIWYG!
    val dm = ctx.resources.displayMetrics
    val shortSide = min(dm.widthPixels, dm.heightPixels).coerceAtLeast(360).toFloat()
    val longSide = max(dm.widthPixels, dm.heightPixels).coerceAtLeast(640).toFloat()
    val portAspect = remember(cfg.screenWidthDp, cfg.screenHeightDp) { (shortSide / longSide).coerceIn(0.38f, 0.72f) }
    val landAspect = remember(cfg.screenWidthDp, cfg.screenHeightDp) { (longSide / shortSide).coerceIn(1.38f, 2.65f) }

    var sourceBmp by remember { mutableStateOf<Bitmap?>(null) }
    var sourceImg by remember { mutableStateOf<ImageBitmap?>(null) }
    var showUrlBox by remember { mutableStateOf(false) }
    var urlDraft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    // 0 = Portrait crop, 1 = Landscape crop
    var cropTab by remember { mutableIntStateOf(0) }
    var portCrop by remember { mutableStateOf(CropRect(0.1f, 0f, 0.9f, 1f)) }
    var landCrop by remember { mutableStateOf(CropRect(0f, 0.1f, 1f, 0.9f)) }
    var dimAlpha by remember { mutableFloatStateOf(StartWallpaper.dimAlpha(ctx)) }
    val hasExisting = remember(StartWallpaper.version) { StartWallpaper.hasWallpaper(ctx) }

    fun resetCropsFor(bmp: Bitmap, keepSaved: Boolean = false) {
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()
        portCrop = (if (keepSaved) StartWallpaper.savedPortRect(ctx) else null)
            ?: CropRect.maxCentered(w, h, portAspect)
        landCrop = (if (keepSaved) StartWallpaper.savedLandRect(ctx) else null)
            ?: CropRect.maxCentered(w, h, landAspect)
    }

    LaunchedEffect(Unit) {
        val prev = withContext(Dispatchers.IO) { StartWallpaper.loadSourceBitmap(ctx) }
        if (prev != null) {
            sourceBmp = prev
            sourceImg = prev.asImageBitmap()
            resetCropsFor(prev, keepSaved = true)
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; errorMsg = null
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { StartWallpaper.decodeFromUri(ctx, uri) }
            busy = false
            if (bmp != null) {
                sourceBmp = bmp
                sourceImg = bmp.asImageBitmap()
                resetCropsFor(bmp, keepSaved = false)
                showUrlBox = false
            } else {
                errorMsg = "Could not load selected image"
            }
        }
    }

    val activeCrop = if (cropTab == 0) portCrop else landCrop
    val activeAspect = if (cropTab == 0) portAspect else landAspect

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0D14))
            .clickable(remember { MutableInteractionSource() }, null) {}
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // ── Top Gallery Crop Bar ──
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlassIconButton(AppleIcons.Close, "Close", onDismiss, size = 40.dp, iconSize = 18.dp, filled = false)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Start page wallpaper", color = Color.White, fontSize = 16.5.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (sourceBmp != null) "Drag box or corners · pinch to zoom" else "Choose from gallery or image URL",
                        color = Color.White.copy(alpha = 0.68f),
                        fontSize = 11.5.sp,
                        maxLines = 1
                    )
                }
                val bmpNow = sourceBmp
                if (bmpNow != null) {
                    GlassIconButton(
                        AppleIcons.Refresh, "Reset crop",
                        onClick = {
                            if (cropTab == 0) portCrop = CropRect.maxCentered(bmpNow.width.toFloat(), bmpNow.height.toFloat(), portAspect)
                            else landCrop = CropRect.maxCentered(bmpNow.width.toFloat(), bmpNow.height.toFloat(), landAspect)
                        },
                        size = 38.dp, iconSize = 18.dp, filled = false
                    )
                    Spacer(Modifier.width(6.dp))
                    GlassPillButton(
                        if (busy) "…" else "Apply",
                        onClick = {
                            if (busy) return@GlassPillButton
                            busy = true
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    StartWallpaper.saveWallpapers(
                                        ctx, bmpNow,
                                        portCrop, portAspect,
                                        landCrop, landAspect,
                                        dimAlpha
                                    )
                                }
                                busy = false
                                if (ok) onSaved("Start page wallpaper applied")
                                else errorMsg = "Could not save wallpaper"
                            }
                        },
                        accent = true
                    )
                }
            }

            // ── Portrait / Landscape Fixed-Aspect Switch ──
            if (sourceBmp != null) {
                GlassSegmented(
                    options = listOf("Portrait", "Landscape"),
                    selected = cropTab,
                    onSelect = { cropTab = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }

            // ── Optional Expandable Image URL Bar ──
            if (showUrlBox || sourceBmp == null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .glassTile(RoundedCornerShape(14.dp), 0.14f)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        if (urlDraft.isEmpty()) Text("Paste image URL (https://…)", color = Color.White.copy(alpha = 0.48f), fontSize = 13.sp)
                        BasicTextField(
                            value = urlDraft,
                            onValueChange = { urlDraft = it; errorMsg = null },
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                            cursorBrush = SolidColor(style.accent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    GlassPillButton(
                        if (busy) "…" else "Load",
                        onClick = {
                            val u = urlDraft.trim()
                            if (u.isEmpty() || busy) return@GlassPillButton
                            busy = true; errorMsg = null
                            scope.launch {
                                val bmp = withContext(Dispatchers.IO) { StartWallpaper.downloadFromUrl(u) }
                                busy = false
                                if (bmp != null) {
                                    sourceBmp = bmp
                                    sourceImg = bmp.asImageBitmap()
                                    resetCropsFor(bmp, keepSaved = false)
                                    showUrlBox = false
                                } else {
                                    errorMsg = "Could not fetch image from URL"
                                }
                            }
                        },
                        accent = sourceBmp == null
                    )
                }
            }

            errorMsg?.let { err ->
                Text(
                    err,
                    color = BadText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp)
                )
            }

            // ── Full Interactive Gallery Crop Canvas (takes all remaining height, zero scroll conflict!) ──
            val img = sourceImg
            val rawBmp = sourceBmp
            if (img != null && rawBmp != null) {
                GalleryFixedAspectCropCanvas(
                    image = img,
                    imgW = rawBmp.width.toFloat(),
                    imgH = rawBmp.height.toFloat(),
                    crop = activeCrop,
                    targetAspect = activeAspect,
                    dimAlpha = dimAlpha,
                    accent = style.accent,
                    onCropChange = { next ->
                        if (cropTab == 0) portCrop = next else landCrop = next
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            } else {
                // Clean empty state before user selects an image
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(horizontal = 28.dp)
                    ) {
                        Box(
                            Modifier
                                .size(64.dp)
                                .glassTile(CircleShape, 0.16f, style.accent),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(AppleIcons.Image, null, tint = style.accent, modifier = Modifier.size(30.dp))
                        }
                        Text("Pick a wallpaper", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Select a photo from your Gallery or load an image URL above, then crop it like your Gallery app.",
                            color = Color.White.copy(alpha = 0.66f),
                            fontSize = 13.sp
                        )
                        Spacer(Modifier.height(4.dp))
                        GlassPillButton(
                            "Choose from Gallery",
                            onClick = { galleryLauncher.launch("image/*") },
                            icon = AppleIcons.Image,
                            accent = true
                        )
                    }
                }
            }

            // ── Bottom Controls Dock (Gallery / URL / Remove + Darken Overlay) ──
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .groupedSurface(CardShape, reactive = false)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (sourceBmp != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Darken overlay", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Text("${(dimAlpha * 100f).roundToInt()}%", color = Color.White.copy(alpha = 0.72f), fontSize = 12.5.sp)
                    }
                    GlassSlider(
                        value = dimAlpha,
                        onValueChange = { dimAlpha = it },
                        valueRange = 0f..0.75f
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WallpaperDockBtn(
                        icon = AppleIcons.Image,
                        label = "Gallery",
                        tint = if (sourceBmp == null) style.accent else Color.White.copy(alpha = 0.92f),
                        highlight = sourceBmp == null,
                        highlightColor = style.accent,
                        modifier = Modifier.weight(1f)
                    ) { galleryLauncher.launch("image/*") }

                    WallpaperDockBtn(
                        icon = AppleIcons.Link,
                        label = if (showUrlBox) "Hide URL" else "URL",
                        tint = if (showUrlBox) style.accent else Color.White.copy(alpha = 0.92f),
                        highlight = showUrlBox,
                        highlightColor = style.accent,
                        modifier = Modifier.weight(1f)
                    ) { showUrlBox = !showUrlBox }

                    if (sourceBmp != null) {
                        WallpaperDockBtn(
                            icon = AppleIcons.RotateRight,
                            label = "Rotate",
                            tint = Color.White.copy(alpha = 0.92f),
                            highlight = false,
                            highlightColor = style.accent,
                            modifier = Modifier.weight(1f)
                        ) {
                            val cur = sourceBmp ?: return@WallpaperDockBtn
                            if (busy) return@WallpaperDockBtn
                            busy = true
                            scope.launch {
                                val rot = withContext(Dispatchers.Default) {
                                    runCatching { StartWallpaper.rotate90(cur) }.getOrNull()
                                }
                                busy = false
                                if (rot != null) {
                                    sourceBmp = rot
                                    sourceImg = rot.asImageBitmap()
                                    resetCropsFor(rot, keepSaved = false)
                                }
                            }
                        }
                    }

                    if (hasExisting) {
                        WallpaperDockBtn(
                            icon = AppleIcons.Delete,
                            label = "Remove",
                            tint = BadText,
                            highlight = true,
                            highlightColor = Bad,
                            modifier = Modifier.weight(1f)
                        ) {
                            StartWallpaper.clear(ctx)
                            onSaved("Wallpaper removed")
                        }
                    }
                }
            }
        }
    }
}

/**
 * Interactive Gallery-style fixed-aspect-ratio crop canvas:
 *  - Fits full photo inside the canvas so the entire image is always visible.
 *  - Drag inside the crop box to reposition smoothly within image bounds.
 *  - Drag any of the 4 L-shaped corner handles to resize with strictly locked [targetAspect].
 *  - Pinch with 2 fingers anywhere to zoom in/out and pan the crop frame effortlessly.
 */
@Composable
private fun GalleryFixedAspectCropCanvas(
    image: ImageBitmap,
    imgW: Float,
    imgH: Float,
    crop: CropRect,
    targetAspect: Float,
    dimAlpha: Float,
    accent: Color,
    onCropChange: (CropRect) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val view = LocalView.current
    var canvasSize by remember { mutableStateOf(IntSize(1, 1)) }
    var activeHandle by remember { mutableIntStateOf(-1) } // -1=none, 0=TL, 1=TR, 2=BL, 3=BR, 4=MOVE

    val latestCrop by rememberUpdatedState(crop)
    val latestOnChange by rememberUpdatedState(onCropChange)
    val padPx = with(density) { 18.dp.toPx() }
    val hitRadiusPx = with(density) { 38.dp.toPx() }

    // Compute exact fitted image rectangle inside the canvas
    val cw = canvasSize.width.toFloat().coerceAtLeast(1f)
    val ch = canvasSize.height.toFloat().coerceAtLeast(1f)
    val availW = (cw - padPx * 2f).coerceAtLeast(1f)
    val availH = (ch - padPx * 2f).coerceAtLeast(1f)
    val fitScale = min(availW / imgW.coerceAtLeast(1f), availH / imgH.coerceAtLeast(1f))
    val dispW = imgW * fitScale
    val dispH = imgH * fitScale
    val imgLeft = (cw - dispW) * 0.5f
    val imgTop = (ch - dispH) * 0.5f

    fun applyCornerResize(cur: CropRect, handle: Int, pointerPx: Offset): CropRect {
        val pxImg = ((pointerPx.x - imgLeft) / dispW * imgW).coerceIn(0f, imgW)
        val pyImg = ((pointerPx.y - imgTop) / dispH * imgH).coerceIn(0f, imgH)
        val isRight = (handle == 1 || handle == 3)
        val isBottom = (handle == 2 || handle == 3)
        val anchorX = if (isRight) cur.left * imgW else cur.right * imgW
        val anchorY = if (isBottom) cur.top * imgH else cur.bottom * imgH

        val maxWAvail = if (isRight) (imgW - anchorX) else anchorX
        val maxHAvail = if (isBottom) (imgH - anchorY) else anchorY
        val maxH = min(maxHAvail, maxWAvail / targetAspect).coerceAtLeast(1f)
        val minH = min(maxH, min(imgH, imgW / targetAspect) * 0.20f)

        val rawW = if (isRight) (pxImg - anchorX) else (anchorX - pxImg)
        val rawH = if (isBottom) (pyImg - anchorY) else (anchorY - pyImg)
        val desiredH = ((rawW / targetAspect) + rawH) * 0.5f
        val newH = desiredH.coerceIn(minH, maxH)
        val newW = newH * targetAspect

        val nl = if (isRight) anchorX else (anchorX - newW)
        val nr = if (isRight) (anchorX + newW) else anchorX
        val nt = if (isBottom) anchorY else (anchorY - newH)
        val nb = if (isBottom) (anchorY + newH) else anchorY
        return CropRect(
            left = (nl / imgW).coerceIn(0f, 1f),
            top = (nt / imgH).coerceIn(0f, 1f),
            right = (nr / imgW).coerceIn(0f, 1f),
            bottom = (nb / imgH).coerceIn(0f, 1f)
        )
    }

    fun applyMove(cur: CropRect, dxPx: Float, dyPx: Float): CropRect {
        val w = cur.width
        val h = cur.height
        val nl = (cur.left + dxPx / dispW).coerceIn(0f, (1f - w).coerceAtLeast(0f))
        val nt = (cur.top + dyPx / dispH).coerceIn(0f, (1f - h).coerceAtLeast(0f))
        return CropRect(nl, nt, nl + w, nt + h)
    }

    fun applyPinch(cur: CropRect, zoomFactor: Float, panDxPx: Float, panDyPx: Float): CropRect {
        val curW = cur.width * imgW
        val curH = cur.height * imgH
        val cx = ((cur.left + cur.right) * 0.5f) * imgW + (panDxPx / dispW) * imgW
        val cy = ((cur.top + cur.bottom) * 0.5f) * imgH + (panDyPx / dispH) * imgH

        val fullMaxH = min(imgH, imgW / targetAspect).coerceAtLeast(1f)
        val minH = fullMaxH * 0.20f
        // Pinching OUT (zoomFactor > 1) zooms IN on the photo -> shrinks crop box cleanly!
        val newH = (curH / zoomFactor.coerceIn(0.65f, 1.55f)).coerceIn(minH, fullMaxH)
        val newW = newH * targetAspect

        val halfW = newW * 0.5f
        val halfH = newH * 0.5f
        val clampedCx = cx.coerceIn(halfW, (imgW - halfW).coerceAtLeast(halfW))
        val clampedCy = cy.coerceIn(halfH, (imgH - halfH).coerceAtLeast(halfH))
        return CropRect(
            left = ((clampedCx - halfW) / imgW).coerceIn(0f, 1f),
            top = ((clampedCy - halfH) / imgH).coerceIn(0f, 1f),
            right = ((clampedCx + halfW) / imgW).coerceIn(0f, 1f),
            bottom = ((clampedCy + halfH) / imgH).coerceIn(0f, 1f)
        )
    }

    Box(
        modifier
            .onSizeChanged { canvasSize = it }
            .pointerInput(imgW, imgH, targetAspect, canvasSize) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val cur = latestCrop
                    val cL = imgLeft + cur.left * dispW
                    val cT = imgTop + cur.top * dispH
                    val cR = imgLeft + cur.right * dispW
                    val cB = imgTop + cur.bottom * dispH

                    val corners = arrayOf(
                        Offset(cL, cT),
                        Offset(cR, cT),
                        Offset(cL, cB),
                        Offset(cR, cB)
                    )
                    var bestHandle = -1
                    var bestDist = hitRadiusPx
                    for (idx in corners.indices) {
                        val d = hypot(down.position.x - corners[idx].x, down.position.y - corners[idx].y)
                        if (d < bestDist) {
                            bestDist = d
                            bestHandle = idx
                        }
                    }
                    var mode = if (bestHandle >= 0) bestHandle else 4
                    activeHandle = mode
                    if (bestHandle >= 0) Haptics.fire(view, Hx.TICK)

                    var prevSingle = down.position
                    var prevPinchDist = -1f
                    var prevCentroid = Offset.Zero

                    while (true) {
                        val ev = awaitPointerEvent()
                        val pressed = ev.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            activeHandle = -1
                            break
                        }
                        if (pressed.size >= 2) {
                            mode = 5
                            activeHandle = 4
                            val p0 = pressed[0].position
                            val p1 = pressed[1].position
                            val dist = hypot(p1.x - p0.x, p1.y - p0.y).coerceAtLeast(1f)
                            val centroid = Offset((p0.x + p1.x) * 0.5f, (p0.y + p1.y) * 0.5f)
                            if (prevPinchDist > 0f) {
                                val zoom = dist / prevPinchDist
                                val cdx = centroid.x - prevCentroid.x
                                val cdy = centroid.y - prevCentroid.y
                                latestOnChange(applyPinch(latestCrop, zoom, cdx, cdy))
                            }
                            prevPinchDist = dist
                            prevCentroid = centroid
                            pressed.forEach { it.consume() }
                        } else {
                            if (mode == 5) {
                                // Transitioned back from 2 fingers to 1 finger: re-anchor cleanly to avoid jump
                                mode = 4
                                prevPinchDist = -1f
                                prevSingle = pressed[0].position
                                pressed[0].consume()
                                continue
                            }
                            val p = pressed[0].position
                            if (mode in 0..3) {
                                latestOnChange(applyCornerResize(latestCrop, mode, p))
                            } else {
                                val dx = p.x - prevSingle.x
                                val dy = p.y - prevSingle.y
                                if (dx != 0f || dy != 0f) {
                                    latestOnChange(applyMove(latestCrop, dx, dy))
                                }
                            }
                            prevSingle = p
                            pressed[0].consume()
                        }
                    }
                }
            }
    ) {
        ComposeCanvas(Modifier.fillMaxSize()) {
            val iL = imgLeft
            val iT = imgTop
            val iW = dispW
            val iH = dispH
            if (iW < 2f || iH < 2f) return@ComposeCanvas

            // 1. Full source photo fitted cleanly inside canvas
            drawImage(
                image = image,
                dstOffset = IntOffset(iL.roundToInt(), iT.roundToInt()),
                dstSize = IntSize(iW.roundToInt().coerceAtLeast(1), iH.roundToInt().coerceAtLeast(1))
            )

            val cL = iL + crop.left * iW
            val cT = iT + crop.top * iH
            val cR = iL + crop.right * iW
            val cB = iT + crop.bottom * iH
            val cW = (cR - cL).coerceAtLeast(1f)
            val cH = (cB - cT).coerceAtLeast(1f)

            // 2. Live darken preview inside the selected crop area
            if (dimAlpha > 0.01f) {
                drawRect(
                    color = Color.Black.copy(alpha = dimAlpha),
                    topLeft = Offset(cL, cT),
                    size = Size(cW, cH)
                )
            }

            // 3. Dark Gallery scrim OUTSIDE the crop box (4 crisp non-overlapping bands)
            val maskColor = Color.Black.copy(alpha = 0.64f)
            if (cT > iT) {
                drawRect(maskColor, Offset(iL, iT), Size(iW, cT - iT))
            }
            if (cB < iT + iH) {
                drawRect(maskColor, Offset(iL, cB), Size(iW, (iT + iH) - cB))
            }
            if (cL > iL) {
                drawRect(maskColor, Offset(iL, cT), Size(cL - iL, cH))
            }
            if (cR < iL + iW) {
                drawRect(maskColor, Offset(cR, cT), Size((iL + iW) - cR, cH))
            }

            // 4. Rule-of-thirds grid lines inside the crop frame
            val gridColor = Color.White.copy(alpha = if (activeHandle >= 0) 0.48f else 0.28f)
            val gridStroke = 0.85.dp.toPx()
            for (k in 1..2) {
                val gx = cL + cW * (k / 3f)
                val gy = cT + cH * (k / 3f)
                drawLine(gridColor, Offset(gx, cT), Offset(gx, cB), strokeWidth = gridStroke)
                drawLine(gridColor, Offset(cL, gy), Offset(cR, gy), strokeWidth = gridStroke)
            }

            // 5. Crisp white frame border
            drawRect(
                color = Color.White.copy(alpha = 0.92f),
                topLeft = Offset(cL, cT),
                size = Size(cW, cH),
                style = Stroke(width = 1.4.dp.toPx())
            )

            // 6. Bold Gallery L-shaped corner handles (active corner lights up in Apple Blue!)
            val arm = min(22.dp.toPx(), min(cW, cH) * 0.30f)
            val hStroke = 3.4.dp.toPx()
            fun drawCorner(idx: Int, x: Float, y: Float, dx: Float, dy: Float) {
                val col = if (activeHandle == idx) accent else Color.White
                drawLine(col, Offset(x, y), Offset(x + dx * arm, y), strokeWidth = hStroke, cap = StrokeCap.Round)
                drawLine(col, Offset(x, y), Offset(x, y + dy * arm), strokeWidth = hStroke, cap = StrokeCap.Round)
            }
            drawCorner(0, cL, cT, +1f, +1f)
            drawCorner(1, cR, cT, -1f, +1f)
            drawCorner(2, cL, cB, +1f, -1f)
            drawCorner(3, cR, cB, -1f, -1f)
        }
    }
}

/** Crisp single-line Gallery-style bottom dock button (icon + unclipped label, never wraps!). */
@Composable
private fun WallpaperDockBtn(
    icon: ImageVector,
    label: String,
    tint: Color,
    highlight: Boolean,
    highlightColor: Color,
    modifier: Modifier = Modifier,
    darkSurface: Boolean = true,
    onClick: () -> Unit
) {
    val btnShape = RoundedCornerShape(16.dp)
    val idleBg = if (darkSurface) Color.White.copy(alpha = 0.08f) else TextPrimary.copy(alpha = 0.075f)
    GlowPress(
        onClick = onClick,
        shape = btnShape,
        modifier = modifier
            .clip(btnShape)
            .background(
                if (highlight) highlightColor.copy(alpha = 0.20f) else idleBg,
                btnShape
            )
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, label, tint = tint, modifier = Modifier.size(19.dp))
            Text(
                label,
                color = tint,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

// ── Add to Home Screen Editor (Custom Name & 1:1 Croppable Icon Image) ───────

@Composable
internal fun HomeShortcutEditorDialog(
    prompt: HomeShortcutPrompt,
    onDismiss: () -> Unit,
    onPin: (label: String, icon: Bitmap?, isCustom: Boolean) -> Unit
) {
    val ctx = LocalContext.current
    val style = LocalGlassStyle.current
    val scope = rememberCoroutineScope()

    var nameDraft by remember(prompt) { mutableStateOf(prompt.defaultLabel) }
    var sourceBmp by remember(prompt) { mutableStateOf<Bitmap?>(null) }
    var sourceImg by remember(prompt) { mutableStateOf<ImageBitmap?>(null) }
    var iconCrop by remember(prompt) { mutableStateOf(CropRect(0f, 0f, 1f, 1f)) }
    var croppedBmp by remember(prompt) { mutableStateOf<Bitmap?>(null) }
    var croppedImg by remember(prompt) { mutableStateOf<ImageBitmap?>(null) }
    var cropping by remember(prompt) { mutableStateOf(false) }

    val siteFavImg = remember(prompt.favicon) { prompt.favicon?.asImageBitmap() }
    var showUrlBox by remember { mutableStateOf(false) }
    var urlDraft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = true) {
        if (cropping) cropping = false else onDismiss()
    }

    fun applyLoadedSource(bmp: Bitmap, openCrop: Boolean = true) {
        val initRect = CropRect.maxCentered(bmp.width.toFloat(), bmp.height.toFloat(), 1f)
        val preview = StartWallpaper.renderCropRect(bmp, initRect, 256, 256)
        sourceBmp = bmp
        sourceImg = bmp.asImageBitmap()
        iconCrop = initRect
        croppedBmp = preview
        croppedImg = preview.asImageBitmap()
        showUrlBox = false
        if (openCrop) cropping = true
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; errorMsg = null
        scope.launch {
            val bmp = withContext(Dispatchers.IO) { StartWallpaper.decodeFromUri(ctx, uri) }
            busy = false
            if (bmp != null) {
                applyLoadedSource(bmp, openCrop = true)
            } else {
                errorMsg = "Could not load selected icon image"
            }
        }
    }

    val previewName = nameDraft.trim().ifBlank { hostOf(prompt.url).removePrefix("www.").ifBlank { "Web App" } }
    val monogram = previewName.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "A"
    val iconShape = RoundedCornerShape(22.dp)

    // Full-screen Gallery-Style 1:1 Icon Cropper (exact same UX as Start Page Wallpaper Cropper!)
    val cropSrcBmp = sourceBmp
    val cropSrcImg = sourceImg
    if (cropping && cropSrcBmp != null && cropSrcImg != null) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xFF0A0D14))
                .clickable(remember { MutableInteractionSource() }, null) {}
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                // Top Crop Bar
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassIconButton(
                        AppleIcons.Close, "Cancel crop",
                        onClick = { cropping = false },
                        size = 40.dp, iconSize = 18.dp, filled = false
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Crop icon (1:1)", color = Color.White, fontSize = 16.5.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Drag box or corners · pinch to zoom",
                            color = Color.White.copy(alpha = 0.68f),
                            fontSize = 11.5.sp,
                            maxLines = 1
                        )
                    }
                    GlassIconButton(
                        AppleIcons.Refresh, "Reset crop",
                        onClick = {
                            iconCrop = CropRect.maxCentered(cropSrcBmp.width.toFloat(), cropSrcBmp.height.toFloat(), 1f)
                        },
                        size = 38.dp, iconSize = 18.dp, filled = false
                    )
                    Spacer(Modifier.width(6.dp))
                    GlassPillButton(
                        if (busy) "…" else "Done",
                        onClick = {
                            if (busy) return@GlassPillButton
                            busy = true
                            val rectSnap = iconCrop
                            scope.launch {
                                val outBmp = withContext(Dispatchers.Default) {
                                    runCatching { StartWallpaper.renderCropRect(cropSrcBmp, rectSnap, 256, 256) }.getOrNull()
                                }
                                busy = false
                                if (outBmp != null) {
                                    croppedBmp = outBmp
                                    croppedImg = outBmp.asImageBitmap()
                                }
                                cropping = false
                            }
                        },
                        accent = true
                    )
                }

                // Full Interactive 1:1 Fixed-Aspect Gallery Crop Canvas
                GalleryFixedAspectCropCanvas(
                    image = cropSrcImg,
                    imgW = cropSrcBmp.width.toFloat(),
                    imgH = cropSrcBmp.height.toFloat(),
                    crop = iconCrop,
                    targetAspect = 1f,
                    dimAlpha = 0f,
                    accent = style.accent,
                    onCropChange = { iconCrop = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )

                // Bottom Controls Dock (Gallery | Rotate 90° | Reset 1:1)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .groupedSurface(CardShape, reactive = false)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WallpaperDockBtn(
                        icon = AppleIcons.Image,
                        label = "Gallery",
                        tint = Color.White.copy(alpha = 0.92f),
                        highlight = false,
                        highlightColor = style.accent,
                        modifier = Modifier.weight(1f)
                    ) { galleryLauncher.launch("image/*") }

                    WallpaperDockBtn(
                        icon = AppleIcons.RotateRight,
                        label = "Rotate",
                        tint = Color.White.copy(alpha = 0.92f),
                        highlight = false,
                        highlightColor = style.accent,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (busy) return@WallpaperDockBtn
                        busy = true
                        scope.launch {
                            val rot = withContext(Dispatchers.Default) {
                                runCatching { StartWallpaper.rotate90(cropSrcBmp) }.getOrNull()
                            }
                            busy = false
                            if (rot != null) {
                                applyLoadedSource(rot, openCrop = true)
                            }
                        }
                    }

                    WallpaperDockBtn(
                        icon = AppleIcons.Refresh,
                        label = "Reset",
                        tint = Color.White.copy(alpha = 0.92f),
                        highlight = false,
                        highlightColor = style.accent,
                        modifier = Modifier.weight(1f)
                    ) {
                        iconCrop = CropRect.maxCentered(cropSrcBmp.width.toFloat(), cropSrcBmp.height.toFloat(), 1f)
                    }
                }
            }
        }
        return
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(scrim(0.54f))
            .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp)
                .widthIn(max = 376.dp)
                .heightIn(max = 620.dp)
                .liquidGlass(CardShape, 1.24f, 0.06f, reactive = false, blurProgress = { 1f })
                .clickable(remember { MutableInteractionSource() }, null) {}
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Add to home screen", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(
                        hostOf(prompt.url).removePrefix("www."),
                        color = TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                GlassIconButton(AppleIcons.Close, "Close", onDismiss, size = 34.dp, iconSize = 16.dp, filled = false)
            }

            // Live 1:1 Home Screen App Icon Preview (tap to Crop if image loaded, else Gallery!)
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    Modifier
                        .size(80.dp)
                        .clip(iconShape)
                        .background(Color(0xFF1C2333), iconShape)
                        .border(1.dp, Color.White.copy(alpha = 0.24f), iconShape)
                        .clickableHaptic {
                            if (sourceBmp != null) cropping = true
                            else galleryLauncher.launch("image/*")
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val curPreview = croppedImg
                    when {
                        curPreview != null -> {
                            Image(
                                bitmap = curPreview,
                                contentDescription = "Custom shortcut icon",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        siteFavImg != null -> {
                            Image(
                                bitmap = siteFavImg,
                                contentDescription = "Site icon",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(46.dp)
                            )
                        }
                        else -> {
                            Text(
                                monogram,
                                color = style.accent,
                                fontSize = 36.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                Text(
                    previewName,
                    color = TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }

            // Editable Shortcut Name Field
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Shortcut name", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .glassTile(RoundedCornerShape(14.dp), 0.14f)
                        .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.weight(1f).padding(vertical = 4.dp)) {
                        if (nameDraft.isEmpty()) {
                            Text("Enter app name", color = TextTertiary, fontSize = 14.sp)
                        }
                        BasicTextField(
                            value = nameDraft,
                            onValueChange = { if (it.length <= 32) nameDraft = it },
                            singleLine = true,
                            textStyle = TextStyle(color = TextPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium),
                            cursorBrush = SolidColor(style.accent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (nameDraft.isNotEmpty()) {
                        GlassIconButton(AppleIcons.Close, "Clear name", { nameDraft = "" }, size = 28.dp, iconSize = 14.dp, filled = false)
                    }
                }
            }

            // Custom Icon Image Controls (Gallery | URL | Crop 1:1 | Reset)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Icon image", color = TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WallpaperDockBtn(
                        icon = AppleIcons.Image,
                        label = "Gallery",
                        tint = if (sourceBmp != null) style.accent else TextPrimary,
                        highlight = sourceBmp != null,
                        highlightColor = style.accent,
                        modifier = Modifier.weight(1f),
                        darkSurface = false
                    ) { galleryLauncher.launch("image/*") }

                    WallpaperDockBtn(
                        icon = AppleIcons.Link,
                        label = if (showUrlBox) "Hide" else "URL",
                        tint = if (showUrlBox) style.accent else TextPrimary,
                        highlight = showUrlBox,
                        highlightColor = style.accent,
                        modifier = Modifier.weight(1f),
                        darkSurface = false
                    ) { showUrlBox = !showUrlBox }

                    if (sourceBmp != null) {
                        WallpaperDockBtn(
                            icon = AppleIcons.Crop,
                            label = "Crop",
                            tint = style.accent,
                            highlight = true,
                            highlightColor = style.accent,
                            modifier = Modifier.weight(1f),
                            darkSurface = false
                        ) { cropping = true }

                        WallpaperDockBtn(
                            icon = AppleIcons.Refresh,
                            label = "Reset",
                            tint = TextSecondary,
                            highlight = false,
                            highlightColor = style.accent,
                            modifier = Modifier.weight(1f),
                            darkSurface = false
                        ) {
                            sourceBmp = null
                            sourceImg = null
                            croppedBmp = null
                            croppedImg = null
                            cropping = false
                            errorMsg = null
                        }
                    }
                }

                if (showUrlBox) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            Modifier
                                .weight(1f)
                                .glassTile(RoundedCornerShape(12.dp), 0.14f)
                                .padding(horizontal = 11.dp, vertical = 9.dp)
                        ) {
                            if (urlDraft.isEmpty()) Text("Paste icon URL (https://…)", color = TextTertiary, fontSize = 12.5.sp)
                            BasicTextField(
                                value = urlDraft,
                                onValueChange = { urlDraft = it; errorMsg = null },
                                singleLine = true,
                                textStyle = TextStyle(color = TextPrimary, fontSize = 12.5.sp),
                                cursorBrush = SolidColor(style.accent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        GlassPillButton(
                            if (busy) "…" else "Load",
                            onClick = {
                                val u = urlDraft.trim()
                                if (u.isEmpty() || busy) return@GlassPillButton
                                busy = true; errorMsg = null
                                scope.launch {
                                    val bmp = withContext(Dispatchers.IO) { StartWallpaper.downloadFromUrl(u) }
                                    busy = false
                                    if (bmp != null) {
                                        applyLoadedSource(bmp, openCrop = true)
                                    } else {
                                        errorMsg = "Could not load image from URL"
                                    }
                                }
                            }
                        )
                    }
                }

                errorMsg?.let { err ->
                    Text(err, color = BadText, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }

            // Bottom Actions: Cancel / Add
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                GlassPillButton("Cancel", onClick = onDismiss)
                GlassPillButton(
                    "Add",
                    onClick = {
                        val picked = croppedBmp
                        onPin(previewName, picked ?: prompt.favicon, picked != null)
                    },
                    accent = true
                )
            }
        }
    }
}
