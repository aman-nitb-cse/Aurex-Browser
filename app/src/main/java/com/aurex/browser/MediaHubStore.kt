package com.aurex.browser

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

@Immutable
internal data class MediaEntry(
    val id: Long,
    val uri: String,
    val path: String?,
    val title: String,
    val folderName: String,
    val folderKey: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    val mime: String,
    val width: Int,
    val height: Int,
    val isVideo: Boolean,
    val albumId: Long = 0L,
    val fromAurexDownloads: Boolean = false
) {
    /** Stable Int key used by [DragSelect] for hold-and-drag multi-selection. */
    val selectId: Int get() = uri.hashCode()
}

@Immutable
internal data class MediaFolder(
    val key: String,
    val name: String,
    val count: Int,
    val totalSize: Long,
    val totalDurationMs: Long,
    val latestModified: Long,
    val preview: MediaEntry
)

@Immutable
internal data class MediaPlaylist(
    val id: String,
    val name: String,
    val uris: List<String>,
    val createdAt: Long
)

internal enum class MediaSort(val label: String) {
    NEWEST("Newest"),
    NAME("Name"),
    SIZE("Size"),
    DURATION("Duration")
}

internal sealed class MediaDeleteResult {
    class Deleted(val count: Int) : MediaDeleteResult()
    class NeedsConsent(val sender: IntentSender, val deletedDirectCount: Int = 0) : MediaDeleteResult()
    object Failed : MediaDeleteResult()
}

internal data class MediaScanResult(
    val videos: List<MediaEntry>,
    val audios: List<MediaEntry>
)

internal object MediaThumbCache {
    private val cache = object : LruCache<String, Bitmap>(14 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun peek(key: String): Bitmap? = cache.get(key)

    fun trim(aggressive: Boolean) {
        runCatching {
            if (aggressive) cache.evictAll()
            else cache.trimToSize(4 * 1024 * 1024)
        }
    }

    suspend fun load(ctx: Context, entry: MediaEntry): Bitmap? {
        val key = (if (entry.isVideo) "v:" else "a:") + entry.uri
        cache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            cache.get(key)?.let { return@withContext it }
            val bmp = runCatching {
                if (entry.isVideo) loadVideoThumb(ctx, entry) else loadAudioArt(ctx, entry)
            }.getOrNull()
            if (bmp != null && !bmp.isRecycled) cache.put(key, bmp)
            bmp
        }
    }

    private fun loadVideoThumb(ctx: Context, entry: MediaEntry): Bitmap? {
        val uri = Uri.parse(entry.uri)
        if (Build.VERSION.SDK_INT >= 29 && uri.scheme.equals("content", true)) {
            runCatching {
                return ctx.contentResolver.loadThumbnail(uri, Size(320, 180), null)
            }
        }
        val f = entry.path?.let { File(it) }?.takeIf { it.isFile }
        if (f != null && Build.VERSION.SDK_INT >= 29) {
            runCatching {
                return ThumbnailUtils.createVideoThumbnail(f, Size(320, 180), null)
            }
        }
        val mmr = MediaMetadataRetriever()
        return try {
            if (f != null) mmr.setDataSource(f.absolutePath)
            else mmr.setDataSource(ctx, uri)
            val raw = mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: mmr.frameAtTime
            raw?.let { scaleDown(it, 320) }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun loadAudioArt(ctx: Context, entry: MediaEntry): Bitmap? {
        if (entry.albumId > 0L) {
            val artUri = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), entry.albumId)
            runCatching {
                if (Build.VERSION.SDK_INT >= 29) {
                    return ctx.contentResolver.loadThumbnail(artUri, Size(192, 192), null)
                }
                ctx.contentResolver.openInputStream(artUri)?.use { ins ->
                    val bytes = ins.readBytes()
                    return decodeSampled(bytes, 192)
                }
            }
        }
        val mmr = MediaMetadataRetriever()
        return try {
            val f = entry.path?.let { File(it) }?.takeIf { it.isFile }
            if (f != null) mmr.setDataSource(f.absolutePath)
            else mmr.setDataSource(ctx, Uri.parse(entry.uri))
            val pic = mmr.embeddedPicture ?: return null
            decodeSampled(pic, 192)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun decodeSampled(bytes: ByteArray, reqPx: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        val maxDim = maxOf(opts.outWidth, opts.outHeight)
        if (maxDim <= 0) return null
        var sample = 1
        while (maxDim / (sample * 2) >= reqPx) sample *= 2
        val dec = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dec)
    }

    private fun scaleDown(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxDim && h <= maxDim) return src
        val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        val out = Bitmap.createScaledBitmap(src, nw, nh, true)
        if (out !== src) src.recycle()
        return out
    }
}

internal object MediaHubStore {
    private const val PREF_FILE = "liquid"
    private const val KEY_FAV_AUDIO = "mh_fav_audio_v1"
    private const val KEY_AUDIO_PLAYLISTS = "mh_playlists_v1"
    private const val KEY_VIDEO_PLAYLISTS = "mh_video_playlists_v1"
    private const val KEY_RECENT = "mh_recent_v1"
    private const val KEY_SHORTCUT_PROMPTED = "mh_shortcut_prompted_v1"
    private const val KEY_ALL_FILES_ASKED = "mh_all_files_asked_v1"
    private const val KEY_SORT_MODE = "mh_sort_mode_v1"
    private const val KEY_SORT_ASC = "mh_sort_asc_v1"

    var favoritesVersion by mutableIntStateOf(0)
        private set
    private val dimCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, Int>>()

    private fun probeDims(ctx: Context, uri: String, path: String?): Pair<Int, Int>? {
        dimCache[uri]?.let { return it }
        val f = path?.let { File(it) }?.takeIf { it.isFile }
        val res = if (f != null) {
            MediaTools.probe(f)?.takeIf { it.width > 0 && it.height > 0 }?.let { it.width to it.height }
        } else {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(ctx, Uri.parse(uri))
                val vw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val vh = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                if (vw > 0 && vh > 0) vw to vh else null
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { mmr.release() }
            }
        }
        if (res != null) { if (dimCache.size > 512) dimCache.clear(); dimCache[uri] = res }
        return res
    }

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

    fun requiredPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 33) {
        arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun hasVideoPermission(ctx: Context): Boolean =
        (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) ||
            if (Build.VERSION.SDK_INT >= 34) {
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
            } else if (Build.VERSION.SDK_INT >= 33) {
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            }

    fun hasAudioPermission(ctx: Context): Boolean =
        (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) ||
            if (Build.VERSION.SDK_INT >= 33) {
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            }

    /** True on Android 7-10 or on Android 11+ when All files access is enabled (zero repeated delete prompts!). */
    fun hasInstantDeleteAccess(): Boolean =
        Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    /** True when [entry] can be deleted silently without Android's per-file delete popup. */
    fun canDeleteSilently(entry: MediaEntry): Boolean =
        hasInstantDeleteAccess() || entry.fromAurexDownloads || entry.uri.startsWith("file:", true)

    fun shouldOfferAllFilesAccess(ctx: Context, targets: List<MediaEntry>): Boolean {
        if (Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()) return false
        if (sp(ctx).getBoolean(KEY_ALL_FILES_ASKED, false)) return false
        return targets.any { !canDeleteSilently(it) }
    }

    fun markAllFilesAccessAsked(ctx: Context) {
        sp(ctx).edit().putBoolean(KEY_ALL_FILES_ASKED, true).apply()
    }

    fun openAllFilesAccessSettings(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val intents = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        )
        for (it in intents) {
            if (runCatching { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return true
        }
        return false
    }

    // ── Scanner (MediaStore + Aurex Downloads fallback) ──────────────────────

    suspend fun scan(ctx: Context): MediaScanResult = withContext(Dispatchers.IO) {
        val videos = ArrayList<MediaEntry>()
        val audios = ArrayList<MediaEntry>()
        val seenKeys = HashSet<String>()

        fun dedupeKey(path: String?, title: String, size: Long, isVideo: Boolean): String {
            if (!path.isNullOrBlank()) return (if (isVideo) "vp:" else "ap:") + path.lowercase(Locale.US)
            return (if (isVideo) "vn:" else "an:") + title.lowercase(Locale.US) + "|" + size
        }

        if (hasVideoPermission(ctx)) {
            runCatching {
                val cols = ArrayList<String>().apply {
                    add(MediaStore.Video.Media._ID)
                    add(MediaStore.Video.Media.DISPLAY_NAME)
                    add(MediaStore.Video.Media.TITLE)
                    add(MediaStore.Video.Media.DURATION)
                    add(MediaStore.Video.Media.SIZE)
                    add(MediaStore.Video.Media.DATE_MODIFIED)
                    add(MediaStore.Video.Media.MIME_TYPE)
                    add(MediaStore.Video.Media.WIDTH)
                    add(MediaStore.Video.Media.HEIGHT)
                    add(MediaStore.Video.Media.BUCKET_ID)
                    add(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                    @Suppress("DEPRECATION")
                    add(MediaStore.Video.Media.DATA)
                    if (Build.VERSION.SDK_INT >= 29) {
                        add(MediaStore.Video.Media.RELATIVE_PATH)
                    }
                }
                ctx.contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    cols.toTypedArray(),
                    "${MediaStore.Video.Media.SIZE} > 1024",
                    null,
                    "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
                )?.use { c ->
                    val iId = c.getColumnIndex(MediaStore.Video.Media._ID)
                    val iDisp = c.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                    val iTitle = c.getColumnIndex(MediaStore.Video.Media.TITLE)
                    val iDur = c.getColumnIndex(MediaStore.Video.Media.DURATION)
                    val iSize = c.getColumnIndex(MediaStore.Video.Media.SIZE)
                    val iMod = c.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED)
                    val iMime = c.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
                    val iW = c.getColumnIndex(MediaStore.Video.Media.WIDTH)
                    val iH = c.getColumnIndex(MediaStore.Video.Media.HEIGHT)
                    val iBId = c.getColumnIndex(MediaStore.Video.Media.BUCKET_ID)
                    val iBName = c.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                    @Suppress("DEPRECATION")
                    val iData = c.getColumnIndex(MediaStore.Video.Media.DATA)
                    val iRel = if (Build.VERSION.SDK_INT >= 29) c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH) else -1
                    var missingDimProbes = 0
                    while (c.moveToNext()) {
                        val id = if (iId >= 0) c.getLong(iId) else continue
                        val disp = if (iDisp >= 0) c.getString(iDisp).orEmpty() else ""
                        val rawTitle = if (iTitle >= 0) c.getString(iTitle).orEmpty() else ""
                        val title = disp.substringBeforeLast('.').ifBlank { rawTitle.ifBlank { "Video" } }
                        val dur = if (iDur >= 0) c.getLong(iDur).coerceAtLeast(0L) else 0L
                        val size = if (iSize >= 0) c.getLong(iSize).coerceAtLeast(0L) else 0L
                        val mod = if (iMod >= 0) c.getLong(iMod) else 0L
                        val mime = if (iMime >= 0) c.getString(iMime).orEmpty().ifBlank { "video/mp4" } else "video/mp4"
                        var w = if (iW >= 0) c.getInt(iW) else 0
                        var h = if (iH >= 0) c.getInt(iH) else 0
                        val bName = if (iBName >= 0) c.getString(iBName).orEmpty().ifBlank { "Videos" } else "Videos"
                        val bKey = if (iBId >= 0) c.getString(iBId).orEmpty().ifBlank { bName.lowercase(Locale.US) } else bName.lowercase(Locale.US)
                        val rel = if (iRel >= 0) c.getString(iRel).orEmpty() else ""
                        val dataPath = if (iData >= 0) c.getString(iData)?.takeIf { it.isNotBlank() } else null
                        val contentUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id).toString()
                        if (w <= 0 || h <= 0) {
                            val cached = dimCache[contentUri]
                            if (cached != null) {
                                w = cached.first; h = cached.second
                            } else if (missingDimProbes < 30) {
                                missingDimProbes++
                                probeDims(ctx, contentUri, dataPath)?.let { (pw, ph) -> w = pw; h = ph }
                            }
                        }
                        val isAurex = bName.equals("AurexBrowser", true) || rel.contains("AurexBrowser", true) ||
                            (dataPath?.contains("AurexBrowser", true) == true)
                        val entry = MediaEntry(
                            id = id,
                            uri = contentUri,
                            path = dataPath,
                            title = title,
                            folderName = bName,
                            folderKey = "v_$bKey",
                            durationMs = dur,
                            sizeBytes = size,
                            dateModifiedSec = mod,
                            mime = mime,
                            width = w,
                            height = h,
                            isVideo = true,
                            fromAurexDownloads = isAurex
                        )
                        seenKeys.add(dedupeKey(dataPath, title, size, true))
                        seenKeys.add("vn:${title.lowercase(Locale.US)}|$size")
                        videos.add(entry)
                    }
                }
            }
        }

        if (hasAudioPermission(ctx)) {
            runCatching {
                val cols = ArrayList<String>().apply {
                    add(MediaStore.Audio.Media._ID)
                    add(MediaStore.Audio.Media.DISPLAY_NAME)
                    add(MediaStore.Audio.Media.TITLE)
                    add(MediaStore.Audio.Media.DURATION)
                    add(MediaStore.Audio.Media.SIZE)
                    add(MediaStore.Audio.Media.DATE_MODIFIED)
                    add(MediaStore.Audio.Media.MIME_TYPE)
                    add(MediaStore.Audio.Media.ALBUM_ID)
                    @Suppress("DEPRECATION")
                    add(MediaStore.Audio.Media.DATA)
                    if (Build.VERSION.SDK_INT >= 29) {
                        add(MediaStore.Audio.Media.BUCKET_ID)
                        add(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME)
                        add(MediaStore.Audio.Media.RELATIVE_PATH)
                    }
                }
                ctx.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    cols.toTypedArray(),
                    "${MediaStore.Audio.Media.SIZE} > 8192",
                    null,
                    "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
                )?.use { c ->
                    val iId = c.getColumnIndex(MediaStore.Audio.Media._ID)
                    val iDisp = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                    val iTitle = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
                    val iDur = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
                    val iSize = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                    val iMod = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                    val iMime = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                    val iAlb = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                    @Suppress("DEPRECATION")
                    val iData = c.getColumnIndex(MediaStore.Audio.Media.DATA)
                    val iBId = if (Build.VERSION.SDK_INT >= 29) c.getColumnIndex(MediaStore.Audio.Media.BUCKET_ID) else -1
                    val iBName = if (Build.VERSION.SDK_INT >= 29) c.getColumnIndex(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME) else -1
                    val iRel = if (Build.VERSION.SDK_INT >= 29) c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH) else -1
                    while (c.moveToNext()) {
                        val id = if (iId >= 0) c.getLong(iId) else continue
                        val dur = if (iDur >= 0) c.getLong(iDur).coerceAtLeast(0L) else 0L
                        val size = if (iSize >= 0) c.getLong(iSize).coerceAtLeast(0L) else 0L
                        if (dur in 1L..2_499L && size < 120_000L) continue
                        val disp = if (iDisp >= 0) c.getString(iDisp).orEmpty() else ""
                        val rawTitle = if (iTitle >= 0) c.getString(iTitle).orEmpty() else ""
                        val title = disp.substringBeforeLast('.').ifBlank { rawTitle.ifBlank { "Audio" } }
                        val mod = if (iMod >= 0) c.getLong(iMod) else 0L
                        val mime = if (iMime >= 0) c.getString(iMime).orEmpty().ifBlank { "audio/mpeg" } else "audio/mpeg"
                        val albId = if (iAlb >= 0) c.getLong(iAlb) else 0L
                        val rel = if (iRel >= 0) c.getString(iRel).orEmpty() else ""
                        val dataPath = if (iData >= 0) c.getString(iData)?.takeIf { it.isNotBlank() } else null
                        val folderFromRel = rel.trimEnd('/').substringAfterLast('/', "")
                        val folderFromPath = dataPath?.let { File(it).parentFile?.name }.orEmpty()
                        val bName = (if (iBName >= 0) c.getString(iBName).orEmpty() else "")
                            .ifBlank { folderFromRel }
                            .ifBlank { folderFromPath }
                            .ifBlank { "Audio" }
                        val bKey = (if (iBId >= 0) c.getString(iBId).orEmpty() else "")
                            .ifBlank { bName.lowercase(Locale.US) }
                        val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString()
                        val isAurex = bName.equals("AurexBrowser", true) || rel.contains("AurexBrowser", true) ||
                            (dataPath?.contains("AurexBrowser", true) == true)
                        val entry = MediaEntry(
                            id = id,
                            uri = contentUri,
                            path = dataPath,
                            title = title,
                            folderName = bName,
                            folderKey = "a_$bKey",
                            durationMs = dur,
                            sizeBytes = size,
                            dateModifiedSec = mod,
                            mime = mime,
                            width = 0,
                            height = 0,
                            isVideo = false,
                            albumId = albId,
                            fromAurexDownloads = isAurex
                        )
                        seenKeys.add(dedupeKey(dataPath, title, size, false))
                        seenKeys.add("an:${title.lowercase(Locale.US)}|$size")
                        audios.add(entry)
                    }
                }
            }
        }

        // Always include Aurex Browser's own downloaded media (works even without storage permission)
        val candidateFiles = LinkedHashMap<String, File>()
        runCatching {
            ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.listFiles()?.forEach { f ->
                if (f.isFile && !f.name.startsWith(".") && f.length() > 1024L) {
                    candidateFiles[f.absolutePath] = f
                }
            }
        }
        runCatching {
            DownloadManager.current?.items?.toList()?.forEach { d ->
                if (d.status == DlStatus.DONE && d.file.isFile && d.file.length() > 1024L) {
                    candidateFiles[d.file.absolutePath] = d.file
                }
            }
        }
        for (f in candidateFiles.values) {
            val ext = f.extension.lowercase(Locale.US)
            val isVid = ext in VIDEO_EXTS
            val isAud = !isVid && (ext in AUDIO_EXTS || MediaTools.isAudioFile(f))
            if (!isVid && !isAud) continue
            val title = f.nameWithoutExtension.ifBlank { f.name }
            val size = f.length()
            val dk1 = dedupeKey(f.absolutePath, title, size, isVid)
            val dk2 = (if (isVid) "vn:" else "an:") + "${title.lowercase(Locale.US)}|$size"
            if (dk1 in seenKeys || dk2 in seenKeys) continue
            seenKeys.add(dk1)
            seenKeys.add(dk2)
            val probed = if (isVid) runCatching { MediaTools.probe(f) }.getOrNull() else null
            val durMs = probed?.durationMs?.takeIf { it > 0L } ?: 0L
            val entry = MediaEntry(
                id = f.absolutePath.hashCode().toLong(),
                uri = Uri.fromFile(f).toString(),
                path = f.absolutePath,
                title = title,
                folderName = "Aurex Downloads",
                folderKey = if (isVid) "v_aurex_dl" else "a_aurex_dl",
                durationMs = durMs,
                sizeBytes = size,
                dateModifiedSec = f.lastModified() / 1000L,
                mime = if (isVid) "video/$ext" else "audio/$ext",
                width = probed?.width ?: 0,
                height = probed?.height ?: 0,
                isVideo = isVid,
                fromAurexDownloads = true
            )
            if (isVid) videos.add(entry) else audios.add(entry)
        }

        MediaScanResult(videos = videos, audios = audios)
    }

    private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "ts", "flv", "wmv")
    private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "wma", "amr")

    fun defaultAscFor(sort: MediaSort): Boolean = sort == MediaSort.NAME

    fun savedSortMode(ctx: Context): MediaSort {
        val idx = sp(ctx).getInt(KEY_SORT_MODE, 0)
        return MediaSort.values().getOrElse(idx) { MediaSort.NEWEST }
    }

    fun savedSortAsc(ctx: Context, mode: MediaSort = savedSortMode(ctx)): Boolean {
        val p = sp(ctx)
        return if (p.contains(KEY_SORT_ASC)) p.getBoolean(KEY_SORT_ASC, defaultAscFor(mode))
        else defaultAscFor(mode)
    }

    fun saveSort(ctx: Context, mode: MediaSort, asc: Boolean) {
        sp(ctx).edit()
            .putInt(KEY_SORT_MODE, mode.ordinal)
            .putBoolean(KEY_SORT_ASC, asc)
            .apply()
    }

    /** Natural case-insensitive alphanumeric comparator so "Episode 2" comes before "Episode 10". */
    fun naturalCompare(a: String, b: String): Int {
        var ia = 0
        var ib = 0
        val la = a.length
        val lb = b.length
        while (ia < la && ib < lb) {
            val ca = a[ia]
            val cb = b[ib]
            if (ca.isDigit() && cb.isDigit()) {
                var za = ia
                while (za < la && a[za] == '0') za++
                var ea = za
                while (ea < la && a[ea].isDigit()) ea++

                var zb = ib
                while (zb < lb && b[zb] == '0') zb++
                var eb = zb
                while (eb < lb && b[eb].isDigit()) eb++

                val lenDiff = (ea - za) - (eb - zb)
                if (lenDiff != 0) return lenDiff
                for (k in 0 until (ea - za)) {
                    val d = a[za + k] - b[zb + k]
                    if (d != 0) return d
                }
                val rawLenDiff = (ea - ia) - (eb - ib)
                if (rawLenDiff != 0) return rawLenDiff
                ia = ea
                ib = eb
            } else {
                val da = ca.lowercaseChar()
                val db = cb.lowercaseChar()
                if (da != db) return da - db
                ia++
                ib++
            }
        }
        return (la - ia) - (lb - ib)
    }

    fun sortEntries(items: List<MediaEntry>, sort: MediaSort, asc: Boolean = defaultAscFor(sort)): List<MediaEntry> {
        if (items.size <= 1) return items
        val cmp = Comparator<MediaEntry> { a, b ->
            val primary = when (sort) {
                MediaSort.NEWEST -> a.dateModifiedSec.compareTo(b.dateModifiedSec)
                MediaSort.NAME -> naturalCompare(a.title, b.title)
                MediaSort.SIZE -> a.sizeBytes.compareTo(b.sizeBytes)
                MediaSort.DURATION -> a.durationMs.compareTo(b.durationMs)
            }
            if (primary != 0) {
                if (asc) primary else -primary
            } else {
                val tie = naturalCompare(a.title, b.title)
                if (tie != 0) tie else a.uri.compareTo(b.uri)
            }
        }
        return items.sortedWith(cmp)
    }

    fun buildFolders(items: List<MediaEntry>, sort: MediaSort, asc: Boolean = defaultAscFor(sort)): List<MediaFolder> {
        val grouped = items.groupBy { it.folderKey }
        val raw = grouped.mapNotNull { (key, list) ->
            val newest = list.maxByOrNull { it.dateModifiedSec } ?: return@mapNotNull null
            MediaFolder(
                key = key,
                name = newest.folderName,
                count = list.size,
                totalSize = list.sumOf { it.sizeBytes },
                totalDurationMs = list.sumOf { it.durationMs },
                latestModified = newest.dateModifiedSec,
                preview = list.firstOrNull() ?: newest
            )
        }
        val cmp = Comparator<MediaFolder> { a, b ->
            val primary = when (sort) {
                MediaSort.NEWEST -> a.latestModified.compareTo(b.latestModified)
                MediaSort.NAME -> naturalCompare(a.name, b.name)
                MediaSort.SIZE -> a.totalSize.compareTo(b.totalSize)
                MediaSort.DURATION -> {
                    val d = a.totalDurationMs.compareTo(b.totalDurationMs)
                    if (d != 0) d else a.count.compareTo(b.count)
                }
            }
            if (primary != 0) {
                if (asc) primary else -primary
            } else {
                naturalCompare(a.name, b.name)
            }
        }
        return raw.sortedWith(cmp)
    }

    fun sortPlaylists(
        playlists: List<MediaPlaylist>,
        byUri: Map<String, MediaEntry>,
        sort: MediaSort,
        asc: Boolean = defaultAscFor(sort)
    ): List<MediaPlaylist> {
        if (playlists.size <= 1) return playlists
        val stats = HashMap<String, Triple<Long, Long, Int>>(playlists.size)
        for (pl in playlists) {
            var totalSz = 0L
            var totalDur = 0L
            var count = 0
            for (u in pl.uris) {
                val e = byUri[u] ?: continue
                totalSz += e.sizeBytes
                totalDur += e.durationMs
                count++
            }
            stats[pl.id] = Triple(totalSz, totalDur, count)
        }
        val cmp = Comparator<MediaPlaylist> { a, b ->
            val sa = stats[a.id] ?: Triple(0L, 0L, 0)
            val sb = stats[b.id] ?: Triple(0L, 0L, 0)
            val primary = when (sort) {
                MediaSort.NEWEST -> a.createdAt.compareTo(b.createdAt)
                MediaSort.NAME -> naturalCompare(a.name, b.name)
                MediaSort.SIZE -> sa.first.compareTo(sb.first)
                MediaSort.DURATION -> {
                    val d = sa.second.compareTo(sb.second)
                    if (d != 0) d else sa.third.compareTo(sb.third)
                }
            }
            if (primary != 0) {
                if (asc) primary else -primary
            } else {
                naturalCompare(a.name, b.name)
            }
        }
        return playlists.sortedWith(cmp)
    }

    // ── Continue Watching & Recently Played ──────────────────────────────────

    /** Canonical SharedPreferences resume key shared by MediaHub, PlayerActivity, and LocalVideoPip. */
    fun localPosKey(uri: String, sizeBytes: Long): String {
        val sz = if (sizeBytes > 0L) sizeBytes
        else if (uri.startsWith("file:", true)) {
            runCatching { File(Uri.parse(uri).path.orEmpty()).length() }.getOrDefault(0L)
        } else 0L
        return "pos2_" + "$uri|$sz".hashCode()
    }

    /** Persists or clears the exact video resume timestamp (works identically across PlayerActivity & LocalVideoPip). */
    fun saveResumePos(ctx: Context, key: String, posMs: Long, durMs: Long) {
        if (key.isBlank()) return
        val prefs = sp(ctx)
        if (!PlayerPrefs.resumePlayback(ctx)) {
            prefs.edit().remove(key).apply()
            return
        }
        if (durMs > 0L && posMs > 1_500L && posMs < durMs - 4_000L) {
            prefs.edit().putLong(key, posMs).apply()
        } else if (durMs > 0L && posMs >= durMs - 4_000L) {
            // Reached the end of the video -> clear saved position so next play starts cleanly from 0:00
            prefs.edit().remove(key).apply()
        }
    }

    fun savedProgressMs(ctx: Context, entry: MediaEntry): Long {
        if (!entry.isVideo) return 0L
        val key = localPosKey(entry.uri, entry.sizeBytes)
        return sp(ctx).getLong(key, 0L)
    }

    fun recordPlayedUri(ctx: Context, uri: String) {
        if (uri.isBlank()) return
        val cur = recentUris(ctx).toMutableList()
        cur.removeAll { it == uri }
        cur.add(0, uri)
        while (cur.size > 18) cur.removeAt(cur.lastIndex)
        val arr = JSONArray()
        cur.forEach { arr.put(it) }
        sp(ctx).edit().putString(KEY_RECENT, arr.toString()).apply()
    }

    fun recordPlayed(ctx: Context, entry: MediaEntry) = recordPlayedUri(ctx, entry.uri)

    fun recentUris(ctx: Context): List<String> {
        val raw = sp(ctx).getString(KEY_RECENT, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            ArrayList<String>(arr.length()).apply {
                for (i in 0 until arr.length()) {
                    val u = arr.optString(i)
                    if (u.isNotBlank()) add(u)
                }
            }
        }.getOrDefault(emptyList())
    }

    // ── Favorites & Custom Playlists (Both Video Web-Series & Audio!) ────────

    fun favoriteUris(ctx: Context): Set<String> =
        sp(ctx).getStringSet(KEY_FAV_AUDIO, emptySet()).orEmpty().toSet()

    fun toggleFavorite(ctx: Context, uri: String): Set<String> {
        val next = favoriteUris(ctx).toMutableSet()
        if (!next.add(uri)) next.remove(uri)
        sp(ctx).edit().putStringSet(KEY_FAV_AUDIO, next).apply()
        favoritesVersion++
        return next
    }

    /** Scrubs hidden video URIs from Continue Watching, Video Playlists, and Downloads so zero trace remains. */
    fun scrubHiddenVideos(ctx: Context, uris: Set<String>, paths: Set<String>) {
        if (uris.isEmpty() && paths.isEmpty()) return
        val app = ctx.applicationContext
        val curRecent = recentUris(app)
        val filteredRecent = curRecent.filterNot { it in uris }
        if (filteredRecent.size != curRecent.size) {
            val arr = JSONArray()
            filteredRecent.forEach { arr.put(it) }
            sp(app).edit().putString(KEY_RECENT, arr.toString()).apply()
        }
        val pls = playlists(app, isVideo = true)
        var plChanged = false
        val nextPls = pls.map { pl ->
            val kept = pl.uris.filterNot { it in uris }
            if (kept.size != pl.uris.size) { plChanged = true; pl.copy(uris = kept) } else pl
        }
        if (plChanged) savePlaylists(app, isVideo = true, nextPls)
        if (paths.isNotEmpty()) {
            val dm = DownloadManager.current
            if (dm != null) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    val matches = dm.items.filter { it.file.absolutePath in paths }
                    if (matches.isNotEmpty()) dm.deleteMany(matches, deleteFile = false)
                }
            }
        }
    }

    private fun plKey(isVideo: Boolean) = if (isVideo) KEY_VIDEO_PLAYLISTS else KEY_AUDIO_PLAYLISTS

    fun playlists(ctx: Context, isVideo: Boolean): List<MediaPlaylist> {
        val raw = sp(ctx).getString(plKey(isVideo), null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            ArrayList<MediaPlaylist>(arr.length()).apply {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val name = o.optString("name")
                    if (id.isBlank() || name.isBlank()) continue
                    val uArr = o.optJSONArray("uris")
                    val uris = ArrayList<String>()
                    if (uArr != null) {
                        for (j in 0 until uArr.length()) {
                            val u = uArr.optString(j)
                            if (u.isNotBlank()) uris.add(u)
                        }
                    }
                    add(MediaPlaylist(id, name, uris, o.optLong("at", 0L)))
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun savePlaylists(ctx: Context, isVideo: Boolean, list: List<MediaPlaylist>) {
        val arr = JSONArray()
        list.forEach { pl ->
            val uArr = JSONArray()
            pl.uris.forEach { uArr.put(it) }
            arr.put(JSONObject().put("id", pl.id).put("name", pl.name).put("uris", uArr).put("at", pl.createdAt))
        }
        sp(ctx).edit().putString(plKey(isVideo), arr.toString()).apply()
    }

    fun createPlaylist(ctx: Context, isVideo: Boolean, name: String): List<MediaPlaylist> {
        val clean = name.trim().take(48)
        if (clean.isEmpty()) return playlists(ctx, isVideo)
        val list = playlists(ctx, isVideo).toMutableList()
        val prefix = if (isVideo) "vpl_" else "pl_"
        val id = "${prefix}${System.currentTimeMillis()}_${(Math.random() * 9999).toInt()}"
        list.add(0, MediaPlaylist(id, clean, emptyList(), System.currentTimeMillis()))
        savePlaylists(ctx, isVideo, list)
        return list
    }

    fun renamePlaylist(ctx: Context, isVideo: Boolean, id: String, newName: String): List<MediaPlaylist> {
        val clean = newName.trim().take(48)
        if (clean.isEmpty()) return playlists(ctx, isVideo)
        val list = playlists(ctx, isVideo).map { if (it.id == id) it.copy(name = clean) else it }
        savePlaylists(ctx, isVideo, list)
        return list
    }

    fun deletePlaylist(ctx: Context, isVideo: Boolean, id: String): List<MediaPlaylist> {
        val list = playlists(ctx, isVideo).filterNot { it.id == id }
        savePlaylists(ctx, isVideo, list)
        return list
    }

    fun addManyToPlaylist(ctx: Context, isVideo: Boolean, playlistId: String, uris: List<String>): List<MediaPlaylist> {
        if (uris.isEmpty()) return playlists(ctx, isVideo)
        val list = playlists(ctx, isVideo).map { pl ->
            if (pl.id == playlistId) {
                val merged = LinkedHashSet<String>(pl.uris.size + uris.size)
                merged.addAll(pl.uris)
                merged.addAll(uris)
                pl.copy(uris = merged.toList())
            } else pl
        }
        savePlaylists(ctx, isVideo, list)
        return list
    }

    fun removeManyFromPlaylist(ctx: Context, isVideo: Boolean, playlistId: String, uris: Set<String>): List<MediaPlaylist> {
        if (uris.isEmpty()) return playlists(ctx, isVideo)
        val list = playlists(ctx, isVideo).map { pl ->
            if (pl.id == playlistId) pl.copy(uris = pl.uris.filterNot { it in uris }) else pl
        }
        savePlaylists(ctx, isVideo, list)
        return list
    }

    // ── Launchers (Video Queue for Web Series + Audio Queue!) ────────────────

    fun launchVideo(ctx: Context, entry: MediaEntry) = launchVideoQueue(ctx, listOf(entry), 0)

    fun launchVideoQueue(ctx: Context, queue: List<MediaEntry>, startIndex: Int) {
        if (queue.isEmpty()) return
        val safeIdx = startIndex.coerceIn(0, queue.lastIndex)
        val primary = queue[safeIdx]
        recordPlayed(ctx, primary)
        MediaCoordinator.claim(MediaOwner.PLAYER_VIDEO, ctx.applicationContext)
        val cap = 250
        val sliceStart = if (queue.size <= cap) 0 else (safeIdx - cap / 2).coerceIn(0, queue.size - cap)
        val slice = if (queue.size <= cap) queue else queue.subList(sliceStart, (sliceStart + cap).coerceAtMost(queue.size))
        val localIdx = (safeIdx - sliceStart).coerceIn(0, slice.lastIndex)
        val i = Intent(ctx, PlayerActivity::class.java).apply {
            putExtra("url", primary.uri)
            putExtra("title", primary.title)
            putExtra("local", true)
            if (primary.durationMs > 0L) putExtra("durMs", primary.durationMs)
            if (slice.size > 1) {
                val uris = ArrayList<String>(slice.size)
                val titles = ArrayList<String>(slice.size)
                val sizes = LongArray(slice.size)
                slice.forEachIndexed { idx, item ->
                    uris.add(item.uri)
                    titles.add(item.title)
                    sizes[idx] = item.sizeBytes
                }
                putStringArrayListExtra("queueUris", uris)
                putStringArrayListExtra("queueTitles", titles)
                putExtra("queueSizes", sizes)
                putExtra("queueStart", localIdx)
            }
        }
        val opts = android.app.ActivityOptions.makeCustomAnimation(ctx, R.anim.aurex_fast_enter, R.anim.aurex_fast_exit).toBundle()
        runCatching { ctx.startActivity(i, opts) }.onFailure { runCatching { ctx.startActivity(i) } }
    }

    fun launchVideoAsAudio(ctx: Context, entry: MediaEntry) {
        recordPlayed(ctx, entry)
        MediaCoordinator.claim(MediaOwner.AUDIO_ENGINE, ctx.applicationContext)
        val i = Intent(ctx, AudioPlayerActivity::class.java).apply {
            putExtra("url", entry.uri)
            putExtra("title", entry.title)
        }
        val opts = android.app.ActivityOptions.makeCustomAnimation(ctx, R.anim.aurex_fast_enter, R.anim.aurex_fast_exit).toBundle()
        runCatching { ctx.startActivity(i, opts) }.onFailure { runCatching { ctx.startActivity(i) } }
    }

    fun launchAudioQueue(ctx: Context, queue: List<MediaEntry>, startIndex: Int, shuffle: Boolean = false) {
        if (queue.isEmpty()) return
        val safeIdx = startIndex.coerceIn(0, queue.lastIndex)
        recordPlayed(ctx, queue[safeIdx])
        MediaCoordinator.claim(MediaOwner.AUDIO_ENGINE, ctx.applicationContext)
        val cap = 400
        val sliceStart = if (queue.size <= cap) 0 else (safeIdx - cap / 2).coerceIn(0, queue.size - cap)
        val slice = if (queue.size <= cap) queue else queue.subList(sliceStart, (sliceStart + cap).coerceAtMost(queue.size))
        val localIdx = (safeIdx - sliceStart).coerceIn(0, slice.lastIndex)
        val uris = ArrayList<String>(slice.size)
        val titles = ArrayList<String>(slice.size)
        val sizes = LongArray(slice.size)
        slice.forEachIndexed { idx, item ->
            uris.add(item.uri)
            titles.add(item.title)
            sizes[idx] = item.sizeBytes
        }
        val i = Intent(ctx, AudioPlayerActivity::class.java).apply {
            putStringArrayListExtra("queueUris", uris)
            putStringArrayListExtra("queueTitles", titles)
            putExtra("queueSizes", sizes)
            putExtra("queueStart", localIdx)
            putExtra("shuffleStart", shuffle)
        }
        val opts = android.app.ActivityOptions.makeCustomAnimation(ctx, R.anim.aurex_fast_enter, R.anim.aurex_fast_exit).toBundle()
        runCatching { ctx.startActivity(i, opts) }.onFailure { runCatching { ctx.startActivity(i) } }
    }

    // ── Single & Batch Share / Zero-Nag Direct Delete ────────────────────────

    private fun shareableUri(ctx: Context, entry: MediaEntry): Uri? {
        val rawUri = Uri.parse(entry.uri)
        if (rawUri.scheme.equals("content", true)) return rawUri
        val f = entry.path?.let { File(it) } ?: rawUri.path?.let { File(it) } ?: return null
        if (!f.exists()) return null
        return runCatching { FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f) }.getOrNull()
    }

    fun shareEntries(ctx: Context, entries: List<MediaEntry>) {
        if (entries.isEmpty()) return
        runCatching {
            val uris = ArrayList<Uri>(entries.size)
            entries.forEach { e -> shareableUri(ctx, e)?.let { uris.add(it) } }
            if (uris.isEmpty()) return
            val allVid = entries.all { it.isVideo }
            val allAud = entries.all { !it.isVideo }
            val mime = when {
                entries.size == 1 -> entries[0].mime.ifBlank { if (entries[0].isVideo) "video/*" else "audio/*" }
                allVid -> "video/*"
                allAud -> "audio/*"
                else -> "*/*"
            }
            val intent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = mime
                    putExtra(Intent.EXTRA_STREAM, uris[0])
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = mime
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            val chooserLabel = if (entries.size == 1) "Share ${entries[0].title}" else "Share ${entries.size} files"
            ctx.startActivity(Intent.createChooser(intent, chooserLabel))
        }
    }

    /**
     * Deletes files silently with ZERO repeated system permission prompts whenever possible:
     *  1. file:// URIs -> direct File.delete()
     *  2. Android 11+ with All files access (`Environment.isExternalStorageManager()`) -> direct File.delete() + MediaStore purge
     *  3. Aurex-owned MediaStore items -> direct ContentResolver.delete() (never needs consent!)
     *  4. External-app MediaStore items without All files access -> single batched `MediaStore.createDeleteRequest`
     */
    fun deleteEntries(ctx: Context, entries: List<MediaEntry>): MediaDeleteResult {
        if (entries.isEmpty()) return MediaDeleteResult.Failed
        var deletedDirect = 0
        val needConsentUris = ArrayList<Uri>()
        val hasAllFiles = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()

        for (entry in entries) {
            val rawUri = Uri.parse(entry.uri)
            if (rawUri.scheme.equals("file", true)) {
                val f = entry.path?.let { File(it) } ?: rawUri.path?.let { File(it) }
                if (f != null && (!f.exists() || f.delete())) {
                    MediaVisibility.onDeleted(ctx, f, null)
                    deletedDirect++
                }
                continue
            }
            if (rawUri.scheme.equals("content", true)) {
                // Fast silent path 1: All files access granted -> delete physical file + MediaStore row directly!
                if (hasAllFiles) {
                    val f = entry.path?.let { File(it) }
                    val fileGone = f != null && (!f.exists() || f.delete())
                    val rowGone = runCatching { ctx.contentResolver.delete(rawUri, null, null) > 0 }.getOrDefault(false)
                    if (fileGone && f != null) {
                        runCatching { MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath), null, null) }
                    }
                    if (fileGone || rowGone) {
                        deletedDirect++
                        continue
                    }
                }
                // Fast silent path 2: Direct ContentResolver delete (works silently on API <= 29 & Aurex-owned items on API 30+!)
                val directOk = runCatching { ctx.contentResolver.delete(rawUri, null, null) > 0 }.getOrDefault(false)
                if (directOk) {
                    deletedDirect++
                } else {
                    needConsentUris.add(rawUri)
                }
            }
        }

        if (needConsentUris.isEmpty()) {
            return if (deletedDirect > 0) MediaDeleteResult.Deleted(deletedDirect) else MediaDeleteResult.Failed
        }
        if (Build.VERSION.SDK_INT >= 30) {
            return runCatching {
                val pi = MediaStore.createDeleteRequest(ctx.contentResolver, needConsentUris)
                MediaDeleteResult.NeedsConsent(pi.intentSender, deletedDirect)
            }.getOrElse {
                if (deletedDirect > 0) MediaDeleteResult.Deleted(deletedDirect) else MediaDeleteResult.Failed
            }
        }
        if (Build.VERSION.SDK_INT == 29) {
            for (u in needConsentUris) {
                try {
                    if (ctx.contentResolver.delete(u, null, null) > 0) deletedDirect++
                } catch (e: android.app.RecoverableSecurityException) {
                    return MediaDeleteResult.NeedsConsent(e.userAction.actionIntent.intentSender, deletedDirect)
                } catch (_: Throwable) {
                }
            }
        }
        return if (deletedDirect > 0) MediaDeleteResult.Deleted(deletedDirect) else MediaDeleteResult.Failed
    }

    // ── Native Standalone Launcher App Icon (Universal All-OS Fix) ───────────
    // Using a real CATEGORY_LAUNCHER <activity-alias> (.MediaPlayerAlias) instead of
    // ShortcutManager pinned shortcuts eliminates the launcher-imposed white ring on
    // HyperOS/MIUI/POCO and the parent-app corner badge on Pixel/One UI/OxygenOS/ColorOS!

    private fun aliasComponent(ctx: Context) =
        android.content.ComponentName(ctx.packageName, "${ctx.packageName}.MediaPlayerAlias")

    fun isAppIconEnabled(ctx: Context): Boolean = runCatching {
        ctx.packageManager.getComponentEnabledSetting(aliasComponent(ctx)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }.getOrDefault(false)

    fun setAppIconEnabled(ctx: Context, enabled: Boolean): Boolean {
        if (enabled) markShortcutPromptShown(ctx)
        return runCatching {
            ctx.packageManager.setComponentEnabledSetting(
                aliasComponent(ctx),
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
            true
        }.getOrDefault(false)
    }

    fun shouldShowFirstTimeShortcutPrompt(ctx: Context): Boolean =
        !sp(ctx).getBoolean(KEY_SHORTCUT_PROMPTED, false) && !isAppIconEnabled(ctx)

    fun markShortcutPromptShown(ctx: Context) {
        sp(ctx).edit().putBoolean(KEY_SHORTCUT_PROMPTED, true).apply()
    }

    // ── Formatting helpers ───────────────────────────────────────────────────

    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return ""
        val totalSec = ms / 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    /** Single source of truth shared with Downloads (`MediaTools.qualityLabel`). */
    fun resTag(w: Int, h: Int): String = MediaTools.qualityLabel(w, h)

    // ── HyperOS / Cross-OS Simultaneous Default Video & Audio Player Helper ──
    // HyperOS Settings -> Default apps calls clearPackagePreferredActivities(pkg) on the whole
    // package, wiping Video when you set Music and vice-versa. Using Android's native Open-with
    // ("Remember my choice" / "Always") chooser binds each MIME type independently so BOTH stay active!

    const val PROBE_VIDEO_NAME = "aurex_default_probe.mp4"
    const val PROBE_AUDIO_NAME = "aurex_default_probe.mp3"

    fun isDefaultProbeUri(uriOrUrl: String?): Boolean {
        if (uriOrUrl.isNullOrBlank()) return false
        return uriOrUrl.contains(PROBE_VIDEO_NAME, ignoreCase = true) ||
            uriOrUrl.contains(PROBE_AUDIO_NAME, ignoreCase = true)
    }

    private fun buildDefaultProbeIntent(ctx: Context, isVideo: Boolean): Intent? = runCatching {
        val f = File(ctx.cacheDir, if (isVideo) PROBE_VIDEO_NAME else PROBE_AUDIO_NAME)
        if (!f.exists() || f.length() == 0L) {
            val bytes = if (isVideo) {
                byteArrayOf(0x00, 0x00, 0x00, 0x14, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6F, 0x6D, 0x00, 0x00, 0x02, 0x00, 0x69, 0x73, 0x6F, 0x6D)
            } else {
                byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
            }
            f.writeBytes(bytes)
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, if (isVideo) "video/mp4" else "audio/mpeg")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }.getOrNull()

    private fun isResolverPkg(pkg: String): Boolean {
        if (pkg.isBlank()) return true
        val l = pkg.lowercase(Locale.US)
        return l == "android" || l.contains("resolver") || l.contains("intentresolver") ||
            l.contains("chooser") || l == "com.android.internal.app"
    }

    /** Returns null when unset, ctx.packageName when Aurex Player is default, or the other app's packageName. */
    fun resolveDefaultMediaPackage(ctx: Context, isVideo: Boolean): String? {
        val probe = buildDefaultProbeIntent(ctx, isVideo) ?: return null
        val ri = runCatching {
            ctx.packageManager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrNull() ?: return null
        val pkg = ri.activityInfo?.packageName.orEmpty()
        return if (isResolverPkg(pkg)) null else pkg
    }

    fun defaultMediaStatusLabel(ctx: Context, isVideo: Boolean): String {
        val pkg = resolveDefaultMediaPackage(ctx, isVideo) ?: return "Not set"
        if (pkg == ctx.packageName) return "Aurex Player"
        return runCatching {
            val ai = ctx.packageManager.getApplicationInfo(pkg, 0)
            ctx.packageManager.getApplicationLabel(ai).toString().ifBlank { "Another app" }
        }.getOrDefault("Another app")
    }

    /**
     * Sets Aurex Player as default for video OR audio without clearing the other slot on HyperOS:
     *  - If unset -> launches native "Open with" chooser (check "Remember my choice / Always" -> Aurex Player).
     *  - If another app holds the default -> opens that app's App Info so user can tap "Clear defaults" once, then retry.
     *  - If already Aurex Player -> returns a confirmation message.
     */
    fun requestSetDefaultMedia(ctx: Context, isVideo: Boolean): String {
        val kindWord = if (isVideo) "video" else "audio"
        val curPkg = resolveDefaultMediaPackage(ctx, isVideo)
        if (curPkg == ctx.packageName) {
            return "Aurex Player is already default for $kindWord"
        }
        if (curPkg != null) {
            val appName = defaultMediaStatusLabel(ctx, isVideo)
            val opened = runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$curPkg"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            }.getOrDefault(false)
            return if (opened) "Tap Clear defaults in $appName, then come back & tap again"
            else "Clear defaults for $appName in Android Settings"
        }
        val probe = buildDefaultProbeIntent(ctx, isVideo) ?: return "Could not open chooser"
        val launched = runCatching { ctx.startActivity(probe); true }.getOrDefault(false)
        return if (launched) "Check Remember my choice / Always, then pick Aurex Player"
        else "Could not open chooser"
    }

}
