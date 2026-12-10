package com.aurex.browser

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class AudioSheet { NONE, QUEUE, SPEED, SLEEP }

/**
 * Dedicated native Aurex Audio Player UI (Apple Music / Liquid Glass):
 *  - Bound to persistent [AudioEngine] + [AudioPlaybackService] (true `mediaPlayback` foreground service).
 *  - Pressing Back or minimizing closes ONLY this screen — music keeps playing seamlessly in the background,
 *    in Dynamic Island / HyperOS Super Island, on Lockscreen, and in Media Player's floating Now Playing bar.
 */
class AudioPlayerActivity : ComponentActivity() {
    companion object {
        const val EXTRA_FROM_NOTIF = "aurex_audio_from_notif"
        const val EXTRA_OPEN_CURRENT = "aurex_audio_open_current"
        @Volatile private var liveInstance: AudioPlayerActivity? = null
        private val SPEED_PRESETS = listOf(0.5f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        private val SLEEP_MINS = listOf(0, 5, 10, 15, 30, 45, 60)
    }

    private fun bringTaskToFront(targetTaskId: Int): Boolean = runCatching {
        val am = getSystemService(android.app.ActivityManager::class.java) ?: return false
        val match = am.appTasks?.firstOrNull { t ->
            val info = t.taskInfo
            val tid = if (Build.VERSION.SDK_INT >= 29) info.taskId else @Suppress("DEPRECATION") info.id
            tid == targetTaskId
        }
        if (match != null) {
            match.moveToFront()
            true
        } else false
    }.getOrDefault(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fromNotif = intent?.getBooleanExtra(EXTRA_FROM_NOTIF, false) == true
        val existing = liveInstance
        if (fromNotif && existing != null && existing !== this && !existing.isFinishing && !existing.isDestroyed) {
            bringTaskToFront(existing.taskId)
            finish()
            return
        }
        liveInstance = this
        AudioEngine.init(applicationContext)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        SystemNavBarHelper.apply(this, dark = true, hideGesturePill = true)
        val incomingData = intent?.data?.toString()
        if (intent?.action == Intent.ACTION_VIEW && MediaHubStore.isDefaultProbeUri(incomingData)) {
            Haptics.fire(null, Hx.SUCCESS)
            android.widget.Toast.makeText(this, AppLang.translate("Aurex Player set as default audio player"), android.widget.Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val openCurrent = fromNotif || intent?.getBooleanExtra(EXTRA_OPEN_CURRENT, false) == true
        if (!(openCurrent && AudioEngine.hasTrack)) {
            loadFromIntent(intent)
        }

        val prefs = getSharedPreferences("liquid", Context.MODE_PRIVATE)
        val glass = prefs.getFloat("glass", 0.72f)
        val bgGlow = prefs.getFloat("bgGlow", 1.0f).coerceIn(0f, 1f)
        val haptics = prefs.getBoolean("haptics", true)
        val glow = prefs.getBoolean("glow", true)
        val hapticLevel = prefs.getInt("hapticLevel", 3)

        val scrollBridge = ViewerScrollBridge()
        val audioComposeView = androidx.compose.ui.platform.ComposeView(this)
        audioComposeView.setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        audioComposeView.setContent {
                androidx.compose.runtime.CompositionLocalProvider(LocalViewerScrollBridge provides scrollBridge) {
            AurexTheme(
                accent = Color(AudioEngine.accentColorInt),
                glass = glass,
                haptics = haptics,
                glow = glow,
                mode = ThemeModes.DARK,
                hapticLevel = hapticLevel,
                bgGlow = bgGlow
            ) {
                AudioPlayerScreen()
            }
        }
            }
        setContentView(ViewerScrollCaptureHost(this, scrollBridge, audioComposeView))
    }

    override fun onResume() {
        super.onResume()
        SystemNavBarHelper.apply(this, dark = true, hideGesturePill = true, updateWindowBg = false)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) SystemNavBarHelper.apply(this, dark = true, hideGesturePill = true, updateWindowBg = false)
    }

    private fun extractExternalUris(i: Intent?): List<Uri> {
        if (i == null) return emptyList()
        val out = ArrayList<Uri>()
        fun addUnique(u: Uri?) {
            if (u != null && out.none { it.toString() == u.toString() }) out.add(u)
        }
        when (i.action) {
            Intent.ACTION_VIEW -> {
                addUnique(i.data)
                i.clipData?.let { cd ->
                    for (idx in 0 until cd.itemCount) addUnique(cd.getItemAt(idx)?.uri)
                }
            }
            Intent.ACTION_SEND -> {
                val stream: Uri? = if (Build.VERSION.SDK_INT >= 33) {
                    i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    i.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                addUnique(stream)
                i.clipData?.let { cd ->
                    for (idx in 0 until cd.itemCount) addUnique(cd.getItemAt(idx)?.uri)
                }
                addUnique(i.data)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= 33) {
                    i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                list?.forEach { addUnique(it) }
                i.clipData?.let { cd ->
                    for (idx in 0 until cd.itemCount) addUnique(cd.getItemAt(idx)?.uri)
                }
            }
            else -> addUnique(i.data)
        }
        return out
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_FROM_NOTIF, false) || intent.getBooleanExtra(EXTRA_OPEN_CURRENT, false)) {
            return
        }
        val qUris = intent.getStringArrayListExtra("queueUris")
        val hasQueue = !qUris.isNullOrEmpty()
        val extUris = extractExternalUris(intent)
        val hasTarget = hasQueue ||
            !intent.getStringExtra("path").isNullOrBlank() ||
            !intent.getStringExtra("url").isNullOrBlank() ||
            extUris.isNotEmpty()
        if (!hasTarget) return
        val incomingUri = if (hasQueue) null
            else intent.getStringExtra("path")?.takeIf { it.isNotBlank() }?.let { Uri.fromFile(File(it)).toString() }
                ?: intent.getStringExtra("url")?.takeIf { it.isNotBlank() }
                ?: extUris.firstOrNull()?.toString()
        val curUri = AudioEngine.currentTrack?.uri
        if (!hasQueue && extUris.size <= 1 && !incomingUri.isNullOrBlank() && incomingUri == curUri) return
        setIntent(intent)
        loadFromIntent(intent)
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
        if (liveInstance === this) liveInstance = null
        // NEVER stop or release AudioEngine here: pressing Back keeps music playing smoothly in background!
        super.onDestroy()
    }

    private fun resolveContentName(uri: Uri): String {
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) return n.substringBeforeLast('.')
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')?.ifBlank { "Audio" } ?: "Audio"
    }

    private fun loadFromIntent(i: Intent) {
        val accentExtra = if (i.hasExtra("accent")) i.getIntExtra("accent", 0xFF0A84FF.toInt()) else null
        val pathExtra = i.getStringExtra("path")?.takeIf { it.isNotBlank() }
        val urlExtra = i.getStringExtra("url")?.takeIf { it.isNotBlank() }
        val extUris = extractExternalUris(i)
        val dataUri = extUris.firstOrNull()
        val ua = i.getStringExtra("ua")
        val cookie = i.getStringExtra("cookie")
        val referer = i.getStringExtra("referer")
        val givenTitle = i.getStringExtra("title")?.trim().orEmpty()
        val givenSourceUrl = i.getStringExtra("sourceUrl")?.trim().orEmpty()

        val dlList = DownloadManager.current?.items?.toList().orEmpty()
        val dlByPath = HashMap<String, DlItem>(dlList.size)
        val dlByName = HashMap<String, DlItem>(dlList.size)
        for (item in dlList) {
            dlByPath[item.file.absolutePath] = item
            dlByName[item.file.name.lowercase(Locale.US)] = item
            dlByName[item.file.nameWithoutExtension.lowercase(Locale.US)] = item
        }

        val contentDisp = if (dataUri != null && dataUri.scheme.equals("content", true)) resolveContentName(dataUri) else ""
        val matchedContentDl = if (dataUri != null && dataUri.scheme.equals("content", true)) {
            val seg = dataUri.lastPathSegment?.substringAfterLast('/').orEmpty()
            dlByName[seg.lowercase(Locale.US)]
                ?: dlByName[seg.substringBeforeLast('.').lowercase(Locale.US)]
                ?: dlByName[contentDisp.lowercase(Locale.US)]
        } else null

        val primaryFile: File? = when {
            pathExtra != null -> File(pathExtra).takeIf { it.isFile }
            urlExtra != null && urlExtra.startsWith("file:", true) -> Uri.parse(urlExtra).path?.let { File(it) }?.takeIf { it.isFile }
            dataUri != null && dataUri.scheme.equals("file", true) -> dataUri.path?.let { File(it) }?.takeIf { it.isFile }
            matchedContentDl != null && matchedContentDl.file.isFile -> matchedContentDl.file
            else -> null
        }

        val items = ArrayList<AudioTrackItem>()
        var startIdx = 0
        var shuffleStart: Boolean? = null

        val queueUris = i.getStringArrayListExtra("queueUris")
        val queueTitles = i.getStringArrayListExtra("queueTitles")
        val queueSizes = i.getLongArrayExtra("queueSizes")
        val hasExplicitQueue = !queueUris.isNullOrEmpty()
        if (hasExplicitQueue && i.hasExtra("shuffleStart")) {
            shuffleStart = i.getBooleanExtra("shuffleStart", false)
        }
        val multiShared = extUris.size > 1 && pathExtra == null && urlExtra == null
        if (hasExplicitQueue && queueUris != null) {
            startIdx = i.getIntExtra("queueStart", 0).coerceIn(0, (queueUris.size - 1).coerceAtLeast(0))
            queueUris.forEachIndexed { idx, uStr ->
                val parsed = runCatching { Uri.parse(uStr) }.getOrNull()
                val localF = if (parsed != null && parsed.scheme.equals("file", true)) {
                    parsed.path?.let { File(it) }?.takeIf { it.isFile }
                } else null
                val tName = queueTitles?.getOrNull(idx)?.takeIf { it.isNotBlank() }
                    ?: localF?.nameWithoutExtension
                    ?: uStr.substringBefore('?').substringAfterLast('/').substringBeforeLast('.').ifBlank { "Audio" }
                val ext = localF?.extension?.uppercase(Locale.US)
                    ?: uStr.substringBefore('?').substringAfterLast('.', "").uppercase(Locale.US).takeIf { it.length in 2..5 }
                    ?: "AUDIO"
                val sz = queueSizes?.getOrNull(idx)?.takeIf { it > 0L } ?: localF?.length() ?: 0L
                val dlHit = localF?.let { dlByPath[it.absolutePath] } ?: dlByName[tName.lowercase(Locale.US)]
                items.add(
                    AudioTrackItem(
                        uri = uStr,
                        title = tName,
                        file = localF,
                        formatTag = ext,
                        sizeBytes = sz,
                        sourceUrl = dlHit?.url.orEmpty()
                    )
                )
            }
        } else if (!multiShared && primaryFile != null) {
            val siblings = primaryFile.parentFile
                ?.listFiles { f -> f.isFile && MediaTools.isAudioFile(f) && !f.name.startsWith(".") && f.length() > 1024L }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
            val list = if (siblings.any { it.absolutePath == primaryFile.absolutePath }) siblings else listOf(primaryFile)
            list.forEachIndexed { idx, f ->
                val isPrimary = f.absolutePath == primaryFile.absolutePath
                if (isPrimary) startIdx = idx
                val dlHit = dlByPath[f.absolutePath] ?: dlByName[f.name.lowercase(Locale.US)]
                val displayName = if (isPrimary && givenTitle.isNotBlank()) {
                    givenTitle.substringBeforeLast('.')
                } else {
                    f.nameWithoutExtension
                }
                val srcUrl = if (isPrimary && givenSourceUrl.isNotBlank()) givenSourceUrl else dlHit?.url.orEmpty()
                items.add(
                    AudioTrackItem(
                        uri = Uri.fromFile(f).toString(),
                        title = displayName.ifBlank { f.name },
                        file = f,
                        formatTag = f.extension.uppercase(Locale.US),
                        sizeBytes = f.length(),
                        sourceUrl = srcUrl
                    )
                )
            }
        } else if (extUris.size > 1 && urlExtra == null) {
            for (u in extUris) {
                val uStr = u.toString()
                val localF = if (u.scheme.equals("file", true)) u.path?.let { File(it) }?.takeIf { it.isFile } else null
                val cName = if (u.scheme.equals("content", true)) resolveContentName(u) else ""
                val tName = localF?.nameWithoutExtension
                    ?: cName.ifBlank { uStr.substringBefore('?').substringAfterLast('/').substringBeforeLast('.').ifBlank { "Audio" } }
                val ext = localF?.extension?.uppercase(Locale.US)
                    ?: cName.substringAfterLast('.', "").uppercase(Locale.US).takeIf { it.length in 2..5 }
                    ?: uStr.substringBefore('?').substringAfterLast('.', "").uppercase(Locale.US).takeIf { it.length in 2..5 }
                    ?: "AUDIO"
                val dlHit = localF?.let { dlByPath[it.absolutePath] } ?: dlByName[tName.lowercase(Locale.US)]
                items.add(
                    AudioTrackItem(
                        uri = uStr,
                        title = tName,
                        file = localF,
                        formatTag = ext,
                        sizeBytes = localF?.length() ?: 0L,
                        sourceUrl = dlHit?.url.orEmpty()
                    )
                )
            }
        } else {
            val targetUri = urlExtra ?: dataUri?.toString()
            if (targetUri.isNullOrBlank()) {
                if (AudioEngine.hasTrack) return
                val dlDir = getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)
                val savedAudio = dlDir
                    ?.listFiles { f -> f.isFile && MediaTools.isAudioFile(f) && !f.name.startsWith(".") && f.length() > 1024L }
                    ?.sortedByDescending { it.lastModified() }
                    .orEmpty()
                if (savedAudio.isNotEmpty()) {
                    savedAudio.forEach { f ->
                        val dlHit = dlByPath[f.absolutePath] ?: dlByName[f.name.lowercase(Locale.US)]
                        items.add(
                            AudioTrackItem(
                                uri = Uri.fromFile(f).toString(),
                                title = f.nameWithoutExtension.ifBlank { f.name },
                                file = f,
                                formatTag = f.extension.uppercase(Locale.US),
                                sizeBytes = f.length(),
                                sourceUrl = dlHit?.url.orEmpty()
                            )
                        )
                    }
                } else {
                    runCatching {
                        startActivity(
                            Intent(this, MediaHubActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                        )
                    }
                    finish()
                    return
                }
            } else {
                val name = givenTitle.ifBlank {
                    if (contentDisp.isNotBlank()) contentDisp
                    else targetUri.substringBefore('?').substringAfterLast('/').substringBeforeLast('.').ifBlank { "Audio" }
                }
                val ext = contentDisp.substringAfterLast('.', "").uppercase(Locale.US).takeIf { it.length in 2..5 }
                    ?: targetUri.substringBefore('?').substringAfterLast('.', "").uppercase(Locale.US).takeIf { it.length in 2..5 }
                    ?: "AUDIO"
                val srcUrl = givenSourceUrl.ifBlank { matchedContentDl?.url.orEmpty() }
                items.add(AudioTrackItem(uri = targetUri, title = name, file = null, formatTag = ext, sourceUrl = srcUrl))
            }
        }

        if (items.isEmpty()) return
        AudioEngine.playQueue(
            ctx = applicationContext,
            items = items,
            startIdx = startIdx,
            shuffleStart = shuffleStart,
            ua = ua,
            cookie = cookie,
            referer = referer,
            accent = accentExtra
        )
    }

    private fun playTrackAt(index: Int) {
        Haptics.fire(null, Hx.TICK)
        AudioEngine.playTrackAt(index)
    }
    private fun togglePlayPause() {
        Haptics.fire(null, if (AudioEngine.isPlaying) Hx.TOGGLE_OFF else Hx.TOGGLE_ON)
        AudioEngine.togglePlayPause()
    }
    private fun skipNext() {
        Haptics.fire(null, Hx.TICK)
        AudioEngine.skipNext()
    }
    private fun skipPrevious() {
        Haptics.fire(null, Hx.TICK)
        AudioEngine.skipPrevious()
    }
    private fun seekBy(deltaMs: Long) = AudioEngine.seekBy(deltaMs)
    private fun seekTo(posMs: Long) = AudioEngine.seekTo(posMs)

    private fun shareCurrentTrack() {
        val item = AudioEngine.currentTrack ?: return
        runCatching {
            val intent = if (item.file != null && item.file.exists()) {
                val uri = FileProvider.getUriForFile(this, "$packageName.files", item.file)
                Intent(Intent.ACTION_SEND)
                    .setType("audio/*")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else if (item.uri.startsWith("content:", true)) {
                Intent(Intent.ACTION_SEND)
                    .setType("audio/*")
                    .putExtra(Intent.EXTRA_STREAM, Uri.parse(item.uri))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, item.sourceUrl.ifBlank { item.uri })
            }
            startActivity(Intent.createChooser(intent, "Share audio"))
        }
    }

    @Composable
    private fun AudioPlayerScreen() {
        val ctx = this@AudioPlayerActivity
        val view = LocalView.current
        val style = LocalGlassStyle.current
        val accent = style.accent
        var activeSheet by remember { mutableStateOf(AudioSheet.NONE) }
        var scrubbing by remember { mutableStateOf(false) }
        var scrubFraction by remember { mutableFloatStateOf(0f) }

        BackHandler(enabled = activeSheet != AudioSheet.NONE) {
            Haptics.fire(view, Hx.WINDOW_CLOSE)
            activeSheet = AudioSheet.NONE
        }

        val queue = AudioEngine.queue
        val currentIndex = AudioEngine.currentIndex
        var hadTrack by remember { mutableStateOf(AudioEngine.hasTrack) }
        LaunchedEffect(AudioEngine.hasTrack) {
            if (AudioEngine.hasTrack) {
                hadTrack = true
            } else if (hadTrack && !isFinishing) {
                finish()
            }
        }
        val isPlaying = AudioEngine.isPlaying
        val isBuffering = AudioEngine.isBuffering
        val positionMs = AudioEngine.positionMs
        val durationMs = AudioEngine.durationMs
        val speed = AudioEngine.speed
        val repeatMode = AudioEngine.repeatMode
        val shuffleOn = AudioEngine.shuffleOn
        val sleepEndsAtMs = AudioEngine.sleepEndsAtMs
        val activeMeta = AudioEngine.activeMeta
        val errorText = AudioEngine.errorText
        var clockTick by remember { mutableIntStateOf(0) }
        LaunchedEffect(sleepEndsAtMs) {
            while (sleepEndsAtMs > 0L) {
                delay(5_000L)
                clockTick++
            }
        }
        @Suppress("UNUSED_EXPRESSION")
        clockTick

        val track = queue.getOrNull(currentIndex)
        val meta = activeMeta
        val skipSec = remember(PlayerPrefs.version) { PlayerPrefs.doubleTapSeekSec(ctx) }
        val skipMs = skipSec * 1_000L
        var favUris by remember(MediaHubStore.favoritesVersion) { mutableStateOf(MediaHubStore.favoriteUris(ctx)) }
        val isFav = track != null && track.uri in favUris
        val favScaleState = animateFloatAsState(
            targetValue = if (isFav) 1.12f else 1f,
            animationSpec = AurexMotion.SpringBouncy,
            label = "audioPlayerFavScale"
        )
        val title = meta?.title?.ifBlank { track?.title ?: "Audio" } ?: (track?.title ?: "Audio")
        val artist = meta?.artist.orEmpty().ifBlank { "Aurex Player" }
        val formatPill = meta?.formatTag.orEmpty()
        val artImage: ImageBitmap? = remember(meta?.artBmp) { meta?.artBmp?.asImageBitmap() }
        val ambient = meta?.ambientColor ?: Color(0xFF1F273B)

        val hasArtTint = meta?.artBmp != null
        val bgBrush = remember(ambient, hasArtTint) {
            val aTop = if (hasArtTint) 0.72f else 0.22f
            val aMid = if (hasArtTint) 0.42f else 0.12f
            Brush.verticalGradient(
                0f to ambient.copy(alpha = aTop),
                0.55f to ambient.copy(alpha = aMid),
                1f to Color.Transparent
            )
        }

        // Apple Music signature: album artwork springs up when playing and settles gently when paused!
        val artScale = animateFloatAsState(
            if (isPlaying) 1f else 0.90f,
            AurexMotion.SpringFluid,
            label = "audioArtScale"
        )

        val safeDur = durationMs.coerceAtLeast(1L)
        val liveFrac = if (scrubbing) scrubFraction else (positionMs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
        val shownPosMs = if (scrubbing) (scrubFraction * safeDur).toLong() else positionMs
        val remMs = (durationMs - shownPosMs).coerceAtLeast(0L)
        val sleepLeftMin = if (sleepEndsAtMs > 0L) {
            (((sleepEndsAtMs - System.currentTimeMillis()).coerceAtLeast(0L) + 59_999L) / 60_000L).toInt()
        } else 0

        Box(Modifier.fillMaxSize()) {
            AppBackground()
            Box(Modifier.fillMaxSize().background(bgBrush))
            Column(
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .comfortableNavBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // ── Top Bar ──
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlassIconButton(
                        AppleIcons.KeyboardArrowDown, "Close audio player",
                        onClick = { finish() },
                        size = 42.dp, iconSize = 22.dp, filled = true
                    )
                    Column(
                        Modifier.weight(1f).padding(horizontal = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            "NOW PLAYING",
                            color = Color.White.copy(alpha = 0.65f),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.1.sp,
                            maxLines = 1
                        )
                        if (formatPill.isNotEmpty()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                formatPill,
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    GlassIconButton(
                        AppleIcons.Share, "Share audio",
                        onClick = { shareCurrentTrack() },
                        size = 42.dp, iconSize = 18.dp, filled = true
                    )
                }

                Spacer(Modifier.weight(0.55f))

                // ── Hero Album Artwork Card ──
                Box(
                    Modifier
                        .fillMaxWidth(0.76f)
                        .widthIn(max = 310.dp)
                        .aspectRatio(1f)
                        .graphicsLayer {
                            val sc = artScale.value
                            scaleX = sc
                            scaleY = sc
                        }
                        .shadow(
                            elevation = if (isPlaying) 24.dp else 10.dp,
                            shape = CardShape,
                            clip = false,
                            ambientColor = ambient.copy(alpha = 0.65f),
                            spotColor = Color.Black.copy(alpha = 0.72f)
                        )
                        .clip(CardShape)
                        .groupedSurface(CardShape, reactive = false),
                    contentAlignment = Alignment.Center
                ) {
                    if (artImage != null) {
                        Image(
                            bitmap = artImage,
                            contentDescription = title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.radialGradient(
                                        0f to accent.copy(alpha = 0.34f),
                                        0.68f to Color(0xFF1F2638),
                                        1f to Color(0xFF121622)
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier
                                    .size(116.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.08f), CircleShape)
                                    .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    AppleIcons.MusicNote,
                                    null,
                                    tint = Color.White.copy(alpha = 0.92f),
                                    modifier = Modifier.size(54.dp)
                                )
                            }
                        }
                    }
                    // Subtle live waveform pill in bottom-right of album art
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(12.dp)
                            .clip(Capsule)
                            .background(Color(0xFF0A0D16).copy(alpha = 0.72f), Capsule)
                            .border(0.75.dp, Color.White.copy(alpha = 0.24f), Capsule)
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                    ) {
                        AudioPlayerWave(playing = isPlaying && !isBuffering, color = Color.White)
                    }
                }

                Spacer(Modifier.weight(0.50f))

                // ── Track Title + Artist + Queue Position ──
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            title,
                            color = Color.White,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.4).sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            if (errorText != null) errorText.orEmpty() else artist,
                            color = if (errorText != null) BadText else Color.White.copy(alpha = 0.72f),
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (track != null) {
                        Spacer(Modifier.width(8.dp))
                        GlowPress(
                            onClick = {
                                val nextFav = !isFav
                                Haptics.fire(view, if (nextFav) Hx.TOGGLE_ON else Hx.TOGGLE_OFF)
                                favUris = MediaHubStore.toggleFavorite(ctx, track.uri)
                            },
                            haptic = false,
                            shape = CircleShape,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                if (isFav) AppleIcons.Favorite else AppleIcons.FavoriteBorder,
                                if (isFav) "Remove from Favorites" else "Add to Favorites",
                                tint = if (isFav) Color(0xFFFF375F) else Color.White.copy(alpha = 0.78f),
                                modifier = Modifier
                                    .size(22.dp)
                                    .graphicsLayer { val s = favScaleState.value; scaleX = s; scaleY = s }
                            )
                        }
                    }
                    if (queue.size > 1) {
                        Spacer(Modifier.width(6.dp))
                        Box(
                            Modifier
                                .clip(Capsule)
                                .background(Color.White.copy(alpha = 0.12f), Capsule)
                                .clickableHaptic(kind = Hx.WINDOW_OPEN) { activeSheet = AudioSheet.QUEUE }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                "${currentIndex + 1} / ${queue.size}",
                                color = Color.White.copy(alpha = 0.90f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // ── Liquid Glass Scrubber + Timestamps ──
                GlassSlider(
                    value = liveFrac,
                    onValueChange = { f ->
                        scrubbing = true
                        scrubFraction = f.coerceIn(0f, 1f)
                    },
                    onValueChangeFinished = {
                        val target = (scrubFraction * safeDur).toLong()
                        scrubbing = false
                        seekTo(target)
                    },
                    onValueChangeCancelled = {
                        scrubbing = false
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        fmtAudioMs(shownPosMs),
                        color = Color.White.copy(alpha = 0.66f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                    Text(
                        if (durationMs > 0L) "-${fmtAudioMs(remMs)}" else "--:--",
                        color = Color.White.copy(alpha = 0.66f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }

                Spacer(Modifier.height(16.dp))

                // ── Main Transport Controls: Prev | -10s | Play/Pause | +10s | Next ──
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    GlowPress(
                        onClick = { skipPrevious() },
                        shape = CircleShape,
                        modifier = Modifier.size(46.dp)
                    ) {
                        Icon(AppleIcons.SkipPrevious, "Previous", tint = Color.White, modifier = Modifier.size(26.dp))
                    }
                    GlowPress(
                        onClick = { seekBy(-skipMs) },
                        shape = CircleShape,
                        modifier = Modifier.size(46.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(AppleIcons.ArrowBack, "Back ${skipSec}s", tint = Color.White.copy(alpha = 0.86f), modifier = Modifier.size(14.dp))
                            Text("$skipSec", color = Color.White.copy(alpha = 0.90f), fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    GlowPress(
                        onClick = {
                            Haptics.fire(view, if (isPlaying) Hx.TOGGLE_OFF else Hx.TOGGLE_ON)
                            togglePlayPause()
                        },
                        haptic = false,
                        shape = CircleShape,
                        modifier = Modifier
                            .size(70.dp)
                            .shadow(14.dp, CircleShape, clip = false, spotColor = Color.Black.copy(alpha = 0.50f))
                            .clip(CircleShape)
                            .background(Color.White, CircleShape)
                    ) {
                        if (isBuffering) {
                            CircularProgressIndicator(Modifier.size(26.dp), color = Color(0xFF0E1015), strokeWidth = 2.6.dp)
                        } else {
                            AnimatedContent(
                                targetState = isPlaying,
                                transitionSpec = {
                                    (fadeIn(tween(85)) + scaleIn(AurexMotion.SpringBloom, initialScale = 0.76f)) togetherWith
                                        (fadeOut(tween(60)) + scaleOut(tween(60), targetScale = 0.76f))
                                },
                                label = "audioPlaySwap"
                            ) { playingNow ->
                                Icon(
                                    if (playingNow) AppleIcons.Pause else AppleIcons.PlayArrow,
                                    if (playingNow) "Pause" else "Play",
                                    tint = Color(0xFF0E1015),
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                        }
                    }
                    GlowPress(
                        onClick = { seekBy(skipMs) },
                        shape = CircleShape,
                        modifier = Modifier.size(46.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("$skipSec", color = Color.White.copy(alpha = 0.90f), fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                            Icon(AppleIcons.ArrowForward, "Forward ${skipSec}s", tint = Color.White.copy(alpha = 0.86f), modifier = Modifier.size(14.dp))
                        }
                    }
                    GlowPress(
                        onClick = { skipNext() },
                        enabled = queue.size > 1,
                        shape = CircleShape,
                        modifier = Modifier.size(46.dp)
                    ) {
                        Icon(AppleIcons.SkipNext, "Next", tint = Color.White, modifier = Modifier.size(26.dp))
                    }
                }

                Spacer(Modifier.height(22.dp))

                // ── Bottom Universal Frosted Glass Action Dock ──
                Row(
                    Modifier
                        .fillMaxWidth()
                        .groupedSurface(CardShape, reactive = false)
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val repActive = repeatMode != Player.REPEAT_MODE_OFF
                    val repLabel = when (repeatMode) {
                        Player.REPEAT_MODE_ONE -> "Repeat 1"
                        Player.REPEAT_MODE_ALL -> "Repeat"
                        else -> "Repeat"
                    }
                    AudioDockBtn(
                        icon = AppleIcons.Shuffle,
                        label = "Shuffle",
                        active = shuffleOn,
                        accent = accent,
                        modifier = Modifier.weight(1f)
                    ) {
                        val nextShuf = AudioEngine.toggleShuffle()
                        Haptics.fire(view, if (nextShuf) Hx.TOGGLE_ON else Hx.TOGGLE_OFF)
                    }
                    AudioDockBtn(
                        icon = AppleIcons.Repeat,
                        label = repLabel,
                        active = repActive,
                        accent = accent,
                        modifier = Modifier.weight(1f)
                    ) {
                        AudioEngine.cycleRepeatMode()
                        Haptics.fire(view, Hx.TICK)
                    }
                    AudioDockBtn(
                        icon = AppleIcons.Speed,
                        label = fmtAudioSpeed(speed),
                        active = abs(speed - 1f) > 0.01f,
                        accent = accent,
                        modifier = Modifier.weight(1f)
                    ) {
                        activeSheet = AudioSheet.SPEED
                    }
                    AudioDockBtn(
                        icon = AppleIcons.Bedtime,
                        label = if (sleepLeftMin > 0) "${sleepLeftMin}m" else "Sleep",
                        active = sleepLeftMin > 0,
                        accent = accent,
                        modifier = Modifier.weight(1f)
                    ) {
                        activeSheet = AudioSheet.SLEEP
                    }
                    if (queue.size > 1) {
                        AudioDockBtn(
                            icon = AppleIcons.QueueMusic,
                            label = "Queue",
                            active = activeSheet == AudioSheet.QUEUE,
                            accent = accent,
                            modifier = Modifier.weight(1f)
                        ) {
                            activeSheet = AudioSheet.QUEUE
                        }
                    }
                }
            }

            // ── Frosted Bottom Sheet for Speed / Sleep / Queue ──
            AnimatedVisibility(
                visible = activeSheet != AudioSheet.NONE,
                enter = fadeIn(tween(150, easing = AurexMotion.EaseApple)),
                exit = fadeOut(tween(120, easing = AurexMotion.EaseExit)),
                modifier = Modifier.fillMaxSize()
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.56f))
                        .clickable(remember { MutableInteractionSource() }, null) { activeSheet = AudioSheet.NONE },
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .comfortableNavBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 14.dp)
                            .groupedSurface(CardShape, reactive = false)
                            .clickable(remember { MutableInteractionSource() }, null) {}
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        when (activeSheet) {
                            AudioSheet.SPEED -> {
                                AudioSheetHead("Playback speed", "Step ±0.25x · ${fmtAudioSpeed(speed)}") { activeSheet = AudioSheet.NONE }
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .glassTile(RoundedCornerShape(14.dp), 0.14f)
                                        .padding(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    val canDec = speed > 0.26f
                                    GlowPress(
                                        onClick = {
                                            val next = (((speed - 0.25f) / 0.25f).roundToInt() * 0.25f).coerceAtLeast(0.25f)
                                            AudioEngine.updateSpeed(next)
                                            Haptics.fire(view, Hx.TICK)
                                        },
                                        enabled = canDec,
                                        haptic = false,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.size(38.dp).glassTile(RoundedCornerShape(10.dp), 0.18f)
                                    ) { Icon(AppleIcons.Remove, "Decrease speed", tint = Color.White, modifier = Modifier.size(18.dp)) }

                                    GlowPress(
                                        onClick = {
                                            AudioEngine.updateSpeed(1f)
                                            Haptics.fire(view, Hx.TAP)
                                        },
                                        enabled = abs(speed - 1f) > 0.01f,
                                        haptic = false,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(1f).height(38.dp)
                                    ) {
                                        Text(
                                            fmtAudioSpeed(speed),
                                            color = if (abs(speed - 1f) > 0.01f) accent else Color.White,
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }

                                    GlowPress(
                                        onClick = {
                                            val next = (((speed + 0.25f) / 0.25f).roundToInt() * 0.25f).coerceAtLeast(0.25f)
                                            AudioEngine.updateSpeed(next)
                                            Haptics.fire(view, Hx.TICK)
                                        },
                                        haptic = false,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.size(38.dp).glassTile(RoundedCornerShape(10.dp), 0.18f)
                                    ) { Icon(AppleIcons.Add, "Increase speed", tint = Color.White, modifier = Modifier.size(18.dp)) }
                                }
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    SPEED_PRESETS.chunked(3).forEach { rowItems ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            rowItems.forEach { preset ->
                                                val sel = abs(speed - preset) < 0.01f
                                                Box(
                                                    Modifier
                                                        .weight(1f)
                                                        .height(36.dp)
                                                        .clip(Capsule)
                                                        .background(if (sel) accent else Color.White.copy(alpha = 0.10f), Capsule)
                                                        .clickableHaptic(kind = Hx.TICK) {
                                                            AudioEngine.updateSpeed(preset)
                                                            activeSheet = AudioSheet.NONE
                                                        },
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        fmtAudioSpeed(preset),
                                                        color = Color.White,
                                                        fontSize = 12.5.sp,
                                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                            repeat(4 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                }
                            }

                            AudioSheet.SLEEP -> {
                                AudioSheetHead("Sleep timer", if (sleepLeftMin > 0) "Pauses in $sleepLeftMin min" else "Off") { activeSheet = AudioSheet.NONE }
                                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    SLEEP_MINS.chunked(4).forEach { rowItems ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            rowItems.forEach { mins ->
                                                val sel = (mins == 0 && sleepEndsAtMs == 0L) || (mins > 0 && abs(sleepLeftMin - mins) <= 1 && sleepEndsAtMs > 0L)
                                                Box(
                                                    Modifier
                                                        .weight(1f)
                                                        .height(36.dp)
                                                        .clip(Capsule)
                                                        .background(if (sel) accent else Color.White.copy(alpha = 0.10f), Capsule)
                                                        .clickableHaptic(kind = Hx.TICK) {
                                                            AudioEngine.setSleepMinutes(mins)
                                                            activeSheet = AudioSheet.NONE
                                                        },
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        if (mins == 0) "Off" else "${mins}m",
                                                        color = Color.White,
                                                        fontSize = 12.5.sp,
                                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                            repeat(4 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                }
                            }

                            AudioSheet.QUEUE -> {
                                val queueListState = androidx.compose.foundation.lazy.rememberLazyListState()
                                RegisterLazyListForScrollCapture(queueListState)
                                AudioSheetHead("Up next", "${queue.size} audio tracks") { activeSheet = AudioSheet.NONE }
                                LazyColumn(
                                    state = queueListState,
                                    modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                                    contentPadding = PaddingValues(vertical = 2.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    itemsIndexed(queue, key = { idx, item -> "${idx}_${item.uri}" }) { idx, item ->
                                        val active = idx == currentIndex
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(if (active) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
                                                .clickableHaptic(kind = Hx.TAP) {
                                                    playTrackAt(idx)
                                                    activeSheet = AudioSheet.NONE
                                                }
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Box(
                                                Modifier
                                                    .size(32.dp)
                                                    .clip(CircleShape)
                                                    .background(if (active) accent else Color.White.copy(alpha = 0.12f), CircleShape),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    if (active && isPlaying) AppleIcons.Audiotrack else AppleIcons.MusicNote,
                                                    null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    item.title,
                                                    color = if (active) Color.White else TextPrimary,
                                                    fontSize = 14.sp,
                                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (item.formatTag.isNotEmpty() || item.sizeBytes > 0L) {
                                                    Text(
                                                        AudioEngine.buildFormatPill(item.formatTag, 0, item.sizeBytes),
                                                        color = TextSecondary,
                                                        fontSize = 11.5.sp,
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            AudioSheet.NONE -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioSheetHead(title: String, subtitle: String, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 16.5.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = TextSecondary, fontSize = 12.sp)
        }
        GlassIconButton(AppleIcons.Close, "Close", onClick = onClose, size = 32.dp, iconSize = 15.dp, filled = false)
    }
}

@Composable
private fun AudioDockBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val tint = if (active) accent else Color.White.copy(alpha = 0.90f)
    val btnShape = RoundedCornerShape(18.dp)
    GlowPress(
        onClick = onClick,
        shape = btnShape,
        modifier = modifier
            .then(if (active) Modifier.background(accent.copy(alpha = 0.18f), btnShape) else Modifier)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, label, tint = tint, modifier = Modifier.size(20.dp))
            Text(
                label,
                color = tint,
                fontSize = 11.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun AudioPlayerWave(playing: Boolean, color: Color) {
    if (!playing) {
        Box(
            Modifier
                .width(15.dp)
                .height(12.dp)
                .drawWithCache {
                    val bw = 2.2.dp.toPx()
                    val gap = 1.9.dp.toPx()
                    val dotH = 2.8.dp.toPx()
                    val cr = CornerRadius(bw * 0.5f, bw * 0.5f)
                    val totalW = bw * 4f + gap * 3f
                    val startX = (size.width - totalW) * 0.5f
                    val topY = (size.height - dotH) * 0.5f
                    val muted = color.copy(alpha = 0.55f)
                    onDrawBehind {
                        for (i in 0..3) {
                            drawRoundRect(muted, Offset(startX + i * (bw + gap), topY), Size(bw, dotH), cr)
                        }
                    }
                }
        )
        return
    }
    val inf = rememberInfiniteTransition(label = "apWave")
    val b0 = inf.animateFloat(0.28f, 0.96f, infiniteRepeatable(tween(400, easing = LinearEasing), RepeatMode.Reverse), label = "ap0")
    val b1 = inf.animateFloat(0.92f, 0.24f, infiniteRepeatable(tween(500, easing = LinearEasing), RepeatMode.Reverse), label = "ap1")
    val b2 = inf.animateFloat(0.36f, 1.00f, infiniteRepeatable(tween(350, easing = LinearEasing), RepeatMode.Reverse), label = "ap2")
    val b3 = inf.animateFloat(0.80f, 0.28f, infiniteRepeatable(tween(460, easing = LinearEasing), RepeatMode.Reverse), label = "ap3")
    Box(
        Modifier
            .width(15.dp)
            .height(12.dp)
            .drawWithCache {
                val bw = 2.2.dp.toPx()
                val gap = 1.9.dp.toPx()
                val minH = 2.8.dp.toPx()
                val cr = CornerRadius(bw * 0.5f, bw * 0.5f)
                val totalW = bw * 4f + gap * 3f
                val startX = (size.width - totalW) * 0.5f
                onDrawBehind {
                    val h0 = (size.height * b0.value).coerceAtLeast(minH)
                    val h1 = (size.height * b1.value).coerceAtLeast(minH)
                    val h2 = (size.height * b2.value).coerceAtLeast(minH)
                    val h3 = (size.height * b3.value).coerceAtLeast(minH)
                    drawRoundRect(color, Offset(startX, (size.height - h0) * 0.5f), Size(bw, h0), cr)
                    drawRoundRect(color, Offset(startX + (bw + gap), (size.height - h1) * 0.5f), Size(bw, h1), cr)
                    drawRoundRect(color, Offset(startX + 2f * (bw + gap), (size.height - h2) * 0.5f), Size(bw, h2), cr)
                    drawRoundRect(color, Offset(startX + 3f * (bw + gap), (size.height - h3) * 0.5f), Size(bw, h3), cr)
                }
            }
    )
}

private fun fmtAudioMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

private fun fmtAudioSpeed(s: Float): String {
    val q = (s * 100f).roundToInt()
    return when {
        q % 100 == 0 -> "${q / 100}x"
        q % 10 == 0 -> "${q / 100}.${(q / 10) % 10}x"
        else -> "${q / 100}.${(q % 100).toString().padStart(2, '0')}x"
    }
}

internal fun extractAudioAmbientColor(bmp: Bitmap?, fallbackAccent: Color): Color {
    if (bmp == null || bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) {
        return androidx.compose.ui.graphics.lerp(fallbackAccent, Color(0xFF141926), 0.62f)
    }
    return runCatching {
        val w = bmp.width
        val h = bmp.height
        val hsv = FloatArray(3)
        var rSum = 0f
        var gSum = 0f
        var bSum = 0f
        var wSum = 0f
        for (gy in 1..6) {
            val py = (h * gy / 7).coerceIn(0, h - 1)
            for (gx in 1..6) {
                val px = (w * gx / 7).coerceIn(0, w - 1)
                val c = bmp.getPixel(px, py)
                val r = android.graphics.Color.red(c)
                val g = android.graphics.Color.green(c)
                val b = android.graphics.Color.blue(c)
                android.graphics.Color.RGBToHSV(r, g, b, hsv)
                if (hsv[2] < 0.10f || hsv[2] > 0.95f) continue
                val wt = 0.25f + hsv[1] * hsv[1] * 2.2f
                rSum += r * wt; gSum += g * wt; bSum += b * wt; wSum += wt
            }
        }
        if (wSum <= 0.01f) return@runCatching androidx.compose.ui.graphics.lerp(fallbackAccent, Color(0xFF141926), 0.62f)
        android.graphics.Color.RGBToHSV(
            (rSum / wSum).roundToInt().coerceIn(0, 255),
            (gSum / wSum).roundToInt().coerceIn(0, 255),
            (bSum / wSum).roundToInt().coerceIn(0, 255),
            hsv
        )
        hsv[1] = if (hsv[1] < 0.12f) 0.22f else hsv[1].coerceIn(0.45f, 0.82f)
        hsv[2] = hsv[2].coerceIn(0.32f, 0.48f)
        Color(android.graphics.Color.HSVToColor(hsv))
    }.getOrDefault(Color(0xFF1F273B))
}

internal fun decodeBoundedBitmap(bytes: ByteArray, maxDim: Int): Bitmap? = runCatching {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    var sample = 1
    while (opts.outWidth / sample > maxDim * 2 || opts.outHeight / sample > maxDim * 2) {
        sample *= 2
    }
    val dec = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dec)
}.getOrNull()
