package com.aurex.browser

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.util.Size
import android.os.Environment
import android.os.SystemClock
import android.content.Intent
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object AurexMediaHub {
    private const val PREFS_NAME = "aurex_media_hub"
    private const val KEY_RESUME_MAP = "local_resume_map_v1"
    private const val VAULT_DIR = "video_vault"
    private const val VAULT_INDEX = "vault_index.json"
    private const val MAX_RESUME_ENTRIES = 120
    private const val SCAN_CACHE_TTL_MS = 12_000L
    private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "ts")
    private val AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wav")
    private val vaultLock = Any()
    private val resumeLock = Any()
    private val scanLock = Any()
    private val probeCache = ConcurrentHashMap<String, Triple<Long, Int, Int>>(64)
    @Volatile private var cachedVideos: List<Map<String, Any>>? = null
    @Volatile private var cachedAudios: List<Map<String, Any>>? = null
    @Volatile private var cachedScanAtMs: Long = 0L
    @Volatile private var cachedPermState: Boolean = false
    @Volatile private var cachedDlDirMtime: Long = -1L

    fun invalidateScanCache() { synchronized(scanLock) { cachedVideos = null; cachedAudios = null; cachedScanAtMs = 0L } }
    fun requiredPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    fun hasMediaPermission(ctx: Context): Boolean = requiredPermissions().any { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

    fun hasAllFilesAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true

    fun openAllFilesAccessSettings(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        return runCatching {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            true
        }.getOrElse {
            runCatching {
                val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(fallback)
                true
            }.getOrDefault(false)
        }
    }

    fun deleteLocalMedia(ctx: Context, uriOrPath: String): Boolean {
        val app = ctx.applicationContext
        val ok = runCatching {
            if (uriOrPath.startsWith("content://", ignoreCase = true)) {
                val uri = Uri.parse(uriOrPath)
                var dataPath: String? = null
                if (hasAllFilesAccess()) {
                    runCatching {
                        app.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                            if (c.moveToFirst()) dataPath = c.getString(0)
                        }
                    }
                }
                val resolverDeleted = runCatching {
                    app.contentResolver.delete(uri, null, null) > 0
                }.getOrDefault(false)
                if (resolverDeleted) {
                    if (!dataPath.isNullOrBlank()) {
                        runCatching { val f = File(dataPath!!); if (f.exists()) f.delete() }
                    }
                    true
                } else if (hasAllFilesAccess() && !dataPath.isNullOrBlank()) {
                    val f = File(dataPath!!)
                    val fileDeleted = if (f.exists()) f.delete() else true
                    if (fileDeleted) {
                        runCatching { app.contentResolver.delete(uri, null, null) }
                        runCatching { MediaScannerConnection.scanFile(app, arrayOf(f.absolutePath), null, null) }
                    }
                    fileDeleted
                } else {
                    false
                }
            } else {
                val f = File(uriOrPath)
                if (f.exists()) {
                    val deleted = f.delete()
                    if (deleted) {
                        runCatching { MediaScannerConnection.scanFile(app, arrayOf(f.absolutePath), null, null) }
                    }
                    deleted
                } else {
                    false
                }
            }
        }.getOrDefault(false)
        if (ok) {
            clearLocalResume(app, uriOrPath)
            invalidateScanCache()
        }
        return ok
    }

    fun onExternalMediaDeleted(ctx: Context, uriOrPath: String) {
        val app = ctx.applicationContext
        clearLocalResume(app, uriOrPath)
        invalidateScanCache()
    }

    fun shareLocalMedia(ctx: Context, uriOrPath: String, mime: String): Boolean {
        val app = ctx.applicationContext
        return runCatching {
            val contentUri = if (uriOrPath.startsWith("content://")) {
                Uri.parse(uriOrPath)
            } else {
                val f = File(uriOrPath)
                if (!f.isFile) return@runCatching false
                FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", f)
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(Intent.createChooser(intent, "Share media").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    fun saveLocalResume(ctx: Context, key: String, posMs: Long, durMs: Long) {
        if (key.isBlank()) return
        synchronized(resumeLock) {
            val sp = ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val map = runCatching { JSONObject(sp.getString(KEY_RESUME_MAP, "{}") ?: "{}") }.getOrDefault(JSONObject())
            if ((durMs > 0L && posMs >= (durMs * 95L) / 100L) || posMs < 2_000L) {
                map.remove(key)
            } else {
                map.put(key, JSONObject().put("posMs", posMs).put("durMs", durMs).put("ts", System.currentTimeMillis()))
                if (map.length() > MAX_RESUME_ENTRIES) {
                    val entries = ArrayList<Pair<String, Long>>(map.length())
                    val ks = map.keys()
                    while (ks.hasNext()) { val k = ks.next(); entries.add(k to (map.optJSONObject(k)?.optLong("ts", 0L) ?: 0L)) }
                    entries.sortBy { it.second }
                    for (i in 0 until (entries.size - MAX_RESUME_ENTRIES)) map.remove(entries[i].first)
                }
            }
            sp.edit().putString(KEY_RESUME_MAP, map.toString()).apply()
        }
    }

    fun clearLocalResume(ctx: Context, key: String?) {
        synchronized(resumeLock) {
            val sp = ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (key.isNullOrBlank()) { sp.edit().remove(KEY_RESUME_MAP).apply(); return }
            val map = runCatching { JSONObject(sp.getString(KEY_RESUME_MAP, "{}") ?: "{}") }.getOrDefault(JSONObject())
            map.remove(key); sp.edit().putString(KEY_RESUME_MAP, map.toString()).apply()
        }
    }

    fun readResumeMap(ctx: Context): Map<String, Map<String, Long>> = synchronized(resumeLock) {
        val raw = ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_RESUME_MAP, null) ?: return@synchronized emptyMap()
        val out = LinkedHashMap<String, Map<String, Long>>()
        runCatching {
            val obj = JSONObject(raw); val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next(); val v = obj.optJSONObject(k) ?: continue
                out[k] = mapOf("posMs" to v.optLong("posMs", 0L), "durMs" to v.optLong("durMs", 0L), "ts" to v.optLong("ts", 0L))
            }
        }
        out
    }

    fun getLocalResumePos(ctx: Context, key: String): Long = synchronized(resumeLock) {
        if (key.isBlank()) return@synchronized 0L
        val raw = ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_RESUME_MAP, null) ?: return@synchronized 0L
        runCatching {
            val v = JSONObject(raw).optJSONObject(key) ?: return@synchronized 0L
            val pos = v.optLong("posMs", 0L)
            val dur = v.optLong("durMs", 0L)
            if (pos < 2_000L || (dur > 0L && pos >= (dur * 95L) / 100L)) 0L else pos
        }.getOrDefault(0L)
    }

    fun scanAllMedia(ctx: Context, force: Boolean = false): Map<String, Any> {
        val app = ctx.applicationContext; val hasPerm = hasMediaPermission(app)
        val dlDir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS); val dlMtime = dlDir?.lastModified() ?: -1L
        val now = SystemClock.uptimeMillis()
        if (!force) {
            val vSnap = cachedVideos; val aSnap = cachedAudios
            if (vSnap != null && aSnap != null && cachedPermState == hasPerm && cachedDlDirMtime == dlMtime && (now - cachedScanAtMs) < SCAN_CACHE_TTL_MS) {
                return mapOf("hasPermission" to hasPerm, "videos" to vSnap, "audios" to aSnap, "resumeMap" to readResumeMap(app))
            }
        }
        val videos = ArrayList<Map<String, Any>>(); val audios = ArrayList<Map<String, Any>>(); val seenKeys = HashSet<String>(256)
        if (hasPerm) { scanMediaStoreVideos(app, videos, seenKeys); scanMediaStoreAudios(app, audios, seenKeys) }
        scanAurexDownloadsDir(dlDir, videos, audios, seenKeys)
        synchronized(scanLock) { cachedVideos = videos; cachedAudios = audios; cachedPermState = hasPerm; cachedDlDirMtime = dlMtime; cachedScanAtMs = SystemClock.uptimeMillis() }
        return mapOf("hasPermission" to hasPerm, "videos" to videos, "audios" to audios, "resumeMap" to readResumeMap(app))
    }

    private fun isReadableContentUri(ctx: Context, uriStr: String): Boolean {
        if (!uriStr.startsWith("content://", ignoreCase = true)) return false
        return runCatching {
            ctx.contentResolver.openFileDescriptor(Uri.parse(uriStr), "r")?.use { pfd ->
                pfd.statSize != 0L
            } == true
        }.getOrDefault(false)
    }

    private fun stripFileScheme(path: String): String =
        if (path.startsWith("file://", ignoreCase = true)) {
            runCatching { Uri.parse(path).path.orEmpty() }.getOrDefault(path.removePrefix("file://"))
        } else {
            path
        }

    private fun isReadableLocalFile(path: String): Boolean {
        val clean = stripFileScheme(path).trim()
        if (clean.isEmpty() || !clean.startsWith("/")) return false
        val f = File(clean)
        return f.isFile && f.canRead() && f.length() > 0L
    }

    private fun mediaStoreActiveFilter(sizeCol: String, minBytes: Long): String {
        val parts = mutableListOf("$sizeCol > $minBytes")
        if (Build.VERSION.SDK_INT >= 29) parts.add("${MediaStore.MediaColumns.IS_PENDING} = 0")
        if (Build.VERSION.SDK_INT >= 30) parts.add("${MediaStore.MediaColumns.IS_TRASHED} = 0")
        return parts.joinToString(" AND ")
    }

    @Suppress("DEPRECATION")
    fun resolvePlayableLocalSource(
        ctx: Context,
        uriOrPath: String,
        fallbackPath: String = "",
        fileName: String = "",
        title: String = ""
    ): String? {
        val app = ctx.applicationContext
        val raw = uriOrPath.trim()
        if (raw.startsWith("content://", ignoreCase = true)) {
            if (isReadableContentUri(app, raw)) return raw
        } else if (isReadableLocalFile(raw)) {
            return stripFileScheme(raw).trim()
        }

        val cleanFallback = stripFileScheme(fallbackPath).trim()
        if (cleanFallback.isNotEmpty() && isReadableLocalFile(cleanFallback)) {
            return cleanFallback
        }

        val candidateNames = LinkedHashSet<String>()
        val fn = fileName.trim()
        if (fn.isNotEmpty()) candidateNames.add(fn)
        if (cleanFallback.isNotEmpty()) {
            val base = File(cleanFallback).name.trim()
            if (base.isNotEmpty()) candidateNames.add(base)
        }
        val cleanTitle = title.trim()
        if (cleanTitle.isNotEmpty()) {
            val hasExt = cleanTitle.contains('.') && cleanTitle.substringAfterLast('.').lowercase(Locale.US) in VIDEO_EXTS
            if (hasExt) {
                candidateNames.add(cleanTitle)
            } else {
                for (ext in listOf("mp4", "mkv", "webm", "mov", "m4v", "ts")) {
                    candidateNames.add("$cleanTitle.$ext")
                }
            }
        }

        val searchDirs = listOfNotNull(
            app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
            runCatching { File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Aurex") }.getOrNull(),
            runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }.getOrNull(),
            runCatching { File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Aurex") }.getOrNull(),
            runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES) }.getOrNull()
        )
        for (dir in searchDirs) {
            if (!dir.isDirectory) continue
            for (name in candidateNames) {
                val f = File(dir, name)
                if (f.isFile && f.canRead() && f.length() > 0L) return f.absolutePath
            }
        }

        val activeFilter = mediaStoreActiveFilter(MediaStore.Video.Media.SIZE, 1024L)
        val proj = arrayOf(MediaStore.Video.Media._ID)
        for (name in candidateNames) {
            val found = runCatching {
                app.contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    proj,
                    "$activeFilter AND ${MediaStore.Video.Media.DISPLAY_NAME} = ?",
                    arrayOf(name),
                    "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
                )?.use { c ->
                    while (c.moveToNext()) {
                        val candidateUri = ContentUris.withAppendedId(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            c.getLong(0)
                        ).toString()
                        if (isReadableContentUri(app, candidateUri)) return@use candidateUri
                    }
                    null
                }
            }.getOrNull()
            if (found != null) return found
        }

        if (cleanFallback.isNotEmpty()) {
            val found = runCatching {
                app.contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    proj,
                    "$activeFilter AND ${MediaStore.Video.Media.DATA} = ?",
                    arrayOf(cleanFallback),
                    "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
                )?.use { c ->
                    while (c.moveToNext()) {
                        val candidateUri = ContentUris.withAppendedId(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            c.getLong(0)
                        ).toString()
                        if (isReadableContentUri(app, candidateUri)) return@use candidateUri
                    }
                    null
                }
            }.getOrNull()
            if (found != null) return found
        }

        if (cleanTitle.length >= 4) {
            val found = runCatching {
                app.contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    proj,
                    "$activeFilter AND ${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?",
                    arrayOf("$cleanTitle%"),
                    "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
                )?.use { c ->
                    while (c.moveToNext()) {
                        val candidateUri = ContentUris.withAppendedId(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            c.getLong(0)
                        ).toString()
                        if (isReadableContentUri(app, candidateUri)) return@use candidateUri
                    }
                    null
                }
            }.getOrNull()
            if (found != null) return found
        }

        if (Build.VERSION.SDK_INT >= 29 && candidateNames.isNotEmpty()) {
            val dlFilter = mediaStoreActiveFilter(MediaStore.Downloads.SIZE, 1024L)
            val dlProj = arrayOf(MediaStore.Downloads._ID)
            for (name in candidateNames) {
                val found = runCatching {
                    app.contentResolver.query(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        dlProj,
                        "$dlFilter AND ${MediaStore.Downloads.DISPLAY_NAME} = ?",
                        arrayOf(name),
                        "${MediaStore.Downloads.DATE_MODIFIED} DESC"
                    )?.use { c ->
                        while (c.moveToNext()) {
                            val candidateUri = ContentUris.withAppendedId(
                                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                c.getLong(0)
                            ).toString()
                            if (isReadableContentUri(app, candidateUri)) return@use candidateUri
                        }
                        null
                    }
                }.getOrNull()
                if (found != null) return found
            }
        }

        invalidateScanCache()
        return null
    }

    @Suppress("DEPRECATION")
    private fun scanMediaStoreVideos(ctx: Context, out: MutableList<Map<String, Any>>, seen: MutableSet<String>) {
        val proj = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.BUCKET_DISPLAY_NAME, MediaStore.Video.Media.DURATION, MediaStore.Video.Media.SIZE, MediaStore.Video.Media.WIDTH, MediaStore.Video.Media.HEIGHT, MediaStore.Video.Media.DATE_MODIFIED, MediaStore.Video.Media.MIME_TYPE, MediaStore.Video.Media.DATA)
        val selection = mediaStoreActiveFilter(MediaStore.Video.Media.SIZE, 1024L)
        runCatching {
            ctx.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj, selection, null, "${MediaStore.Video.Media.DATE_MODIFIED} DESC")?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID); val iName = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME); val iBucket = c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME); val iDur = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION); val iSize = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE); val iW = c.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH); val iH = c.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT); val iDate = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED); val iMime = c.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE); val iData = c.getColumnIndex(MediaStore.Video.Media.DATA)
                var count = 0
                while (c.moveToNext() && count < 400) {
                    val id = c.getLong(iId); val name = c.getString(iName).orEmpty().ifBlank { "Video_$id" }; val size = c.getLong(iSize)
                    val filePath = if (iData >= 0) c.getString(iData).orEmpty() else ""
                    if (filePath.isNotEmpty()) {
                        val f = File(filePath)
                        if (f.parentFile?.canRead() == true && !f.isFile) continue
                    }
                    if (!seen.add("v:${name.lowercase(Locale.US)}:$size")) continue
                    out.add(mapOf("uri" to ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id).toString(), "filePath" to filePath, "title" to name.substringBeforeLast('.'), "fileName" to name, "folder" to c.getString(iBucket).orEmpty().ifBlank { "Videos" }, "artist" to "", "mime" to c.getString(iMime).orEmpty().ifBlank { "video/mp4" }, "durationMs" to c.getLong(iDur), "sizeBytes" to size, "width" to c.getInt(iW), "height" to c.getInt(iH), "dateSec" to c.getLong(iDate), "isVideo" to true))
                    count++
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun scanMediaStoreAudios(ctx: Context, out: MutableList<Map<String, Any>>, seen: MutableSet<String>) {
        val proj = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.BUCKET_DISPLAY_NAME, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.SIZE, MediaStore.Audio.Media.DATE_MODIFIED, MediaStore.Audio.Media.MIME_TYPE, MediaStore.Audio.Media.DATA)
        val selection = mediaStoreActiveFilter(MediaStore.Audio.Media.SIZE, 2048L)
        runCatching {
            ctx.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj, selection, null, "${MediaStore.Audio.Media.DATE_MODIFIED} DESC")?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID); val iName = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME); val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE); val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST); val iBucket = c.getColumnIndexOrThrow(MediaStore.Audio.Media.BUCKET_DISPLAY_NAME); val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION); val iSize = c.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE); val iDate = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED); val iMime = c.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE); val iData = c.getColumnIndex(MediaStore.Audio.Media.DATA)
                var count = 0
                while (c.moveToNext() && count < 400) {
                    val id = c.getLong(iId); val name = c.getString(iName).orEmpty().ifBlank { "Audio_$id" }; val size = c.getLong(iSize)
                    val filePath = if (iData >= 0) c.getString(iData).orEmpty() else ""
                    if (filePath.isNotEmpty()) {
                        val f = File(filePath)
                        if (f.parentFile?.canRead() == true && !f.isFile) continue
                    }
                    if (!seen.add("a:${name.lowercase(Locale.US)}:$size")) continue
                    val rawTitle = c.getString(iTitle).orEmpty().trim(); val rawArtist = c.getString(iArtist).orEmpty().trim()
                    out.add(mapOf("uri" to ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id).toString(), "title" to rawTitle.ifBlank { name.substringBeforeLast('.') }, "fileName" to name, "folder" to c.getString(iBucket).orEmpty().ifBlank { "Music" }, "artist" to (if (rawArtist == "<unknown>") "" else rawArtist), "mime" to c.getString(iMime).orEmpty().ifBlank { "audio/mpeg" }, "durationMs" to c.getLong(iDur), "sizeBytes" to size, "width" to 0, "height" to 0, "dateSec" to c.getLong(iDate), "isVideo" to false))
                    count++
                }
            }
        }
    }

    private fun scanAurexDownloadsDir(dir: File?, videos: MutableList<Map<String, Any>>, audios: MutableList<Map<String, Any>>, seen: MutableSet<String>) {
        val files = dir?.listFiles() ?: return
        val dlVids = ArrayList<Map<String, Any>>(); val dlAuds = ArrayList<Map<String, Any>>()
        for (f in files.sortedByDescending { it.lastModified() }) {
            if (!f.isFile) continue; val len = f.length(); if (len < 2048L) continue
            val ext = f.extension.lowercase(Locale.US); val isVid = ext in VIDEO_EXTS; val isAud = ext in AUDIO_EXTS
            if (!isVid && !isAud) continue
            if (!seen.add("${if (isVid) "v" else "a"}:${f.name.lowercase(Locale.US)}:$len")) continue
            val mtime = f.lastModified(); val meta = probeDurationAndResCached(f.absolutePath, len, mtime)
            val item = mapOf("uri" to f.absolutePath, "filePath" to f.absolutePath, "title" to f.nameWithoutExtension, "fileName" to f.name, "folder" to "Aurex Downloads", "artist" to "", "mime" to (if (isVid) "video/mp4" else "audio/mp4"), "durationMs" to meta.first, "sizeBytes" to len, "width" to meta.second, "height" to meta.third, "dateSec" to (mtime / 1000L), "isVideo" to isVid)
            if (isVid) dlVids.add(item) else dlAuds.add(item)
        }
        if (dlVids.isNotEmpty()) videos.addAll(0, dlVids)
        if (dlAuds.isNotEmpty()) audios.addAll(0, dlAuds)
    }

    private fun probeDurationAndResCached(path: String, sizeBytes: Long, lastModMs: Long): Triple<Long, Int, Int> {
        val k = "$path|$sizeBytes|$lastModMs"
        probeCache[k]?.let { return it }
        val res = probeDurationAndRes(path)
        if (probeCache.size >= 256) probeCache.clear()
        probeCache[k] = res
        return res
    }

    private fun probeDurationAndRes(pathOrUri: String, ctx: Context? = null): Triple<Long, Int, Int> {
        val mmr = MediaMetadataRetriever()
        return try {
            if (pathOrUri.startsWith("content://") && ctx != null) mmr.setDataSource(ctx, Uri.parse(pathOrUri)) else mmr.setDataSource(pathOrUri)
            Triple(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L, mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0, mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0)
        } catch (_: Throwable) { Triple(0L, 0, 0) } finally { runCatching { mmr.release() } }
    }

    private fun vaultDir(ctx: Context): File = AurexVaultCrypto.vaultRootDir(ctx)
    private fun legacyVaultDir(ctx: Context): File = File(ctx.applicationContext.filesDir, VAULT_DIR)

    private fun vaultThumbDir(ctx: Context): File {
        val d = File(vaultDir(ctx), ".thumbs")
        if (!d.exists()) d.mkdirs()
        val nomedia = File(d, ".nomedia")
        if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
        return d
    }

    private fun resolveVaultFile(ctx: Context, fileName: String): File {
        val primary = File(vaultDir(ctx), fileName)
        if (primary.isFile) return primary
        val legacy = File(legacyVaultDir(ctx), fileName)
        if (legacy.isFile) return legacy
        return primary
    }

    private fun readVaultArray(ctx: Context): JSONArray {
        val dir = vaultDir(ctx)
        val encIdx = File(dir, "index.axm")
        if (encIdx.isFile) {
            val dec = runCatching { AurexVaultCrypto.decryptMeta(ctx, encIdx.readBytes()) }.getOrNull()
            if (dec != null) {
                return runCatching { JSONArray(String(dec, Charsets.UTF_8)) }.getOrDefault(JSONArray())
            }
        }
        // One-time transparent migration from legacy plaintext vault_index.json
        val legacyIdx = File(legacyVaultDir(ctx), VAULT_INDEX)
        if (legacyIdx.isFile) {
            val arr = runCatching { JSONArray(legacyIdx.readText()) }.getOrDefault(JSONArray())
            if (arr.length() > 0) {
                writeVaultArray(ctx, arr)
                runCatching { legacyIdx.delete() }
            }
            return arr
        }
        return JSONArray()
    }

    private fun writeVaultArray(ctx: Context, arr: JSONArray) {
        val dir = vaultDir(ctx)
        val encIdx = File(dir, "index.axm")
        val tmp = File(dir, "index.axm.tmp")
        runCatching {
            val enc = AurexVaultCrypto.encryptMeta(ctx, arr.toString().toByteArray(Charsets.UTF_8))
            tmp.writeBytes(enc)
            if (!tmp.renameTo(encIdx)) {
                encIdx.writeBytes(enc)
                tmp.delete()
            }
        }.onFailure { runCatching { tmp.delete() } }
    }

    fun listVaultItems(ctx: Context): List<Map<String, Any>> = synchronized(vaultLock) {
        val arr = readVaultArray(ctx); val out = ArrayList<Map<String, Any>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val f = resolveVaultFile(ctx, o.optString("vaultFileName"))
            if (!f.isFile) continue
            out.add(
                mapOf(
                    "id" to o.optString("id"),
                    "title" to o.optString("title"),
                    "originalName" to o.optString("originalName"),
                    "mime" to o.optString("mime", "video/mp4"),
                    "sizeBytes" to o.optLong("sizeBytes", AurexVaultCrypto.plainSizeBytes(f)),
                    "durationMs" to o.optLong("durationMs", 0L),
                    "hiddenAtMs" to o.optLong("hiddenAtMs", 0L),
                    "vaultPath" to f.absolutePath,
                    "isVideo" to o.optBoolean("isVideo", true)
                )
            )
        }
        out
    }

    fun hideIntoVault(ctx: Context, sourceUriOrPath: String, title: String, originalName: String, mime: String, durationMs: Long, isVideo: Boolean): Map<String, Any> = synchronized(vaultLock) {
        val app = ctx.applicationContext
        val dir = vaultDir(app)
        val id = UUID.randomUUID().toString()
        val vaultFileName = "v_${id.replace("-", "").take(16)}.axm"
        val destFile = File(dir, vaultFileName)
        val plainSize = runCatching {
            val inp = if (sourceUriOrPath.startsWith("content://")) {
                app.contentResolver.openInputStream(Uri.parse(sourceUriOrPath))
            } else {
                FileInputStream(File(sourceUriOrPath))
            }
            if (inp == null) return@runCatching -1L
            inp.use { src -> AurexVaultCrypto.encryptStreamToFile(app, src, destFile) }
        }.getOrDefault(-1L)
        if (plainSize <= 0L || !destFile.isFile) {
            runCatching { destFile.delete() }
            return mapOf("ok" to false, "error" to "Could not encrypt file into private vault")
        }

        // Delete original source media (on Android 11+ without All Files Access, flag for MediaStore.createDeleteRequest)
        var sourceDeleted = false
        if (sourceUriOrPath.startsWith("content://")) {
            sourceDeleted = runCatching {
                app.contentResolver.delete(Uri.parse(sourceUriOrPath), null, null) > 0
            }.getOrDefault(false)
        } else {
            val srcFile = File(sourceUriOrPath)
            val dlDir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            if ((dlDir != null && srcFile.absolutePath.startsWith(dlDir.absolutePath)) || hasAllFilesAccess()) {
                sourceDeleted = runCatching { srcFile.delete() }.getOrDefault(false)
            }
        }

        clearLocalResume(app, sourceUriOrPath)
        val entry = JSONObject()
            .put("id", id)
            .put("title", title.ifBlank { originalName.substringBeforeLast('.') })
            .put("originalName", originalName.ifBlank { "vault_media.mp4" })
            .put("mime", mime.ifBlank { if (isVideo) "video/mp4" else "audio/mp4" })
            .put("sizeBytes", plainSize)
            .put("durationMs", durationMs)
            .put("hiddenAtMs", System.currentTimeMillis())
            .put("vaultFileName", vaultFileName)
            .put("isVideo", isVideo)
            .put("enc", 1)
        val arr = readVaultArray(app)
        val next = JSONArray().put(entry)
        for (i in 0 until arr.length()) next.put(arr.get(i))
        writeVaultArray(app, next)
        invalidateScanCache()
        mapOf(
            "ok" to true,
            "id" to id,
            "vaultPath" to destFile.absolutePath,
            "sourceDeleted" to sourceDeleted,
            "needsDeleteConsent" to (!sourceDeleted && sourceUriOrPath.startsWith("content://", ignoreCase = true))
        )
    }

    fun exportFromVault(ctx: Context, id: String): Map<String, Any> = synchronized(vaultLock) {
        val app = ctx.applicationContext
        val arr = readVaultArray(app)
        var target: JSONObject? = null
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == id && target == null) target = o else kept.put(o)
        }
        val item = target ?: return mapOf("ok" to false, "error" to "Vault item not found")
        val srcFile = resolveVaultFile(app, item.optString("vaultFileName"))
        if (!srcFile.isFile) return mapOf("ok" to false, "error" to "Vault file missing")
        val origName = item.optString("originalName", "restored_media.mp4")
        val mime = item.optString("mime", "video/mp4")
        val isVid = item.optBoolean("isVideo", true)
        val exportedOk = runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                val collection = if (isVid) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, origName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, if (isVid) "${Environment.DIRECTORY_MOVIES}/Aurex Restored" else "${Environment.DIRECTORY_MUSIC}/Aurex Restored")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = app.contentResolver.insert(collection, cv) ?: return@runCatching false
                try {
                    val outStream = app.contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("Could not open output stream")
                    val decOk = outStream.use { out -> AurexVaultCrypto.decryptFileToStream(app, srcFile, out) }
                    if (!decOk) throw IllegalStateException("Decryption failed")
                    app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    true
                } catch (t: Throwable) {
                    runCatching { app.contentResolver.delete(uri, null, null) }
                    throw t
                }
            } else {
                @Suppress("DEPRECATION")
                val baseDir = Environment.getExternalStoragePublicDirectory(
                    if (isVid) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_MUSIC
                )
                val outDir = File(baseDir, "Aurex Restored").apply { mkdirs() }
                val dst = File(outDir, origName)
                val decOk = FileOutputStream(dst).use { out -> AurexVaultCrypto.decryptFileToStream(app, srcFile, out) }
                if (!decOk) {
                    runCatching { dst.delete() }
                    return@runCatching false
                }
                MediaScannerConnection.scanFile(app, arrayOf(dst.absolutePath), arrayOf(mime), null)
                true
            }
        }.getOrDefault(false)
        if (!exportedOk) return mapOf("ok" to false, "error" to "Could not restore media file")
        runCatching { srcFile.delete() }
        deleteVaultThumbForPath(app, srcFile.absolutePath)
        writeVaultArray(app, kept)
        invalidateScanCache()
        mapOf("ok" to true, "name" to origName)
    }

    private fun deleteVaultThumbForPath(ctx: Context, vaultPath: String) {
        val dir = vaultThumbDir(ctx)
        for (prefix in arrayOf("v|", "a|")) {
            val key = "$prefix$vaultPath"
            val hash = runCatching {
                MessageDigest.getInstance("SHA-1")
                    .digest(key.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
            }.getOrNull() ?: continue
            runCatching { File(dir, "$hash.thumb").delete() }
        }
    }

    fun deleteFromVault(ctx: Context, id: String): Boolean = synchronized(vaultLock) {
        val app = ctx.applicationContext
        val arr = readVaultArray(app)
        val kept = JSONArray()
        var removed = false
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == id) {
                val f = resolveVaultFile(app, o.optString("vaultFileName"))
                runCatching { f.delete() }
                deleteVaultThumbForPath(app, f.absolutePath)
                removed = true
            } else {
                kept.put(o)
            }
        }
        if (removed) { writeVaultArray(app, kept); invalidateScanCache() }
        removed
    }

    private fun vaultShareDir(ctx: Context): File = File(ctx.applicationContext.cacheDir, "vault_share").apply { if (!exists()) mkdirs() }

    fun clearVaultShareCache(ctx: Context) {
        runCatching {
            val dir = File(ctx.applicationContext.cacheDir, "vault_share")
            dir.listFiles()?.forEach { runCatching { it.delete() } }
        }
    }

    fun shareVaultItem(ctx: Context, id: String): Map<String, Any> = synchronized(vaultLock) {
        val app = ctx.applicationContext
        val arr = readVaultArray(app)
        var target: JSONObject? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") == id) { target = o; break }
        }
        val item = target ?: return mapOf("ok" to false, "error" to "Vault item not found")
        val srcFile = resolveVaultFile(app, item.optString("vaultFileName"))
        if (!srcFile.isFile) return mapOf("ok" to false, "error" to "Vault file missing")
        val safeName = item.optString("originalName", "vault_media.mp4").replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "vault_media.mp4" }
        val mime = item.optString("mime", if (item.optBoolean("isVideo", true)) "video/mp4" else "audio/mp4")
        val outFile = File(vaultShareDir(app), safeName)
        val ok = runCatching {
            val decOk = FileOutputStream(outFile).use { out -> AurexVaultCrypto.decryptFileToStream(app, srcFile, out) }
            if (!decOk) {
                runCatching { outFile.delete() }
                return@runCatching false
            }
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", outFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(Intent.createChooser(intent, "Share from vault").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
        if (ok) mapOf("ok" to true) else mapOf("ok" to false, "error" to "Could not share vault item")
    }

    private val thumbLock = Any()
    private val thumbNegativeCache = ConcurrentHashMap<String, Long>(64)

    fun getMediaThumbPath(ctx: Context, uriOrPath: String, isVideo: Boolean): String? {
        if (uriOrPath.isBlank()) return null
        val app = ctx.applicationContext
        val key = "${if (isVideo) "v" else "a"}|$uriOrPath"
        val negAt = thumbNegativeCache[key]
        if (negAt != null && (SystemClock.uptimeMillis() - negAt) < 120_000L) return null
        val localFile = if (!uriOrPath.startsWith("content://", ignoreCase = true)) File(uriOrPath) else null
        val isVaultFile = localFile != null && (
            localFile.absolutePath.startsWith(vaultDir(app).absolutePath) ||
                localFile.absolutePath.startsWith(legacyVaultDir(app).absolutePath)
            )
        val dir = if (isVaultFile) vaultThumbDir(app) else File(app.cacheDir, "media_thumbs").apply { if (!exists()) mkdirs() }
        val hash = runCatching {
            MessageDigest.getInstance("SHA-1")
                .digest(key.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }.getOrElse { key.hashCode().toString(16) }
        val outFile = File(dir, if (isVaultFile) "$hash.thumb" else "$hash.jpg")
        if (outFile.isFile && outFile.length() > 256L) return outFile.absolutePath

        var bmp: Bitmap? = null
        try {
            val isContent = uriOrPath.startsWith("content://", ignoreCase = true)
            if (isVideo) {
                if (isContent && Build.VERSION.SDK_INT >= 29) {
                    bmp = runCatching { app.contentResolver.loadThumbnail(Uri.parse(uriOrPath), Size(480, 300), null) }.getOrNull()
                }
                if (bmp == null) {
                    val mmr = MediaMetadataRetriever()
                    try {
                        when {
                            isContent -> mmr.setDataSource(app, Uri.parse(uriOrPath))
                            localFile != null && AurexVaultCrypto.isEncryptedVaultFile(localFile) ->
                                mmr.setDataSource(AurexVaultCrypto.openMediaDataSource(app, localFile))
                            else -> mmr.setDataSource(uriOrPath)
                        }
                        bmp = if (Build.VERSION.SDK_INT >= 27) {
                            runCatching { mmr.getScaledFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 300) }.getOrNull()
                                ?: runCatching { mmr.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 300) }.getOrNull()
                        } else {
                            runCatching { mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) }.getOrNull()
                                ?: runCatching { mmr.getFrameAtTime(-1L) }.getOrNull()
                        }
                    } catch (_: Throwable) {
                    } finally {
                        runCatching { mmr.release() }
                    }
                }
            } else {
                val mmr = MediaMetadataRetriever()
                try {
                    if (isContent) mmr.setDataSource(app, Uri.parse(uriOrPath)) else mmr.setDataSource(uriOrPath)
                    val art = mmr.embeddedPicture
                    if (art != null && art.isNotEmpty()) {
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(art, 0, art.size, opts)
                        val maxDim = maxOf(opts.outWidth, opts.outHeight).coerceAtLeast(1)
                        var sample = 1
                        while (maxDim / sample > 360) sample *= 2
                        bmp = BitmapFactory.decodeByteArray(art, 0, art.size, BitmapFactory.Options().apply { inSampleSize = sample })
                    }
                } catch (_: Throwable) {
                } finally {
                    runCatching { mmr.release() }
                }
                if (bmp == null && isContent && Build.VERSION.SDK_INT >= 29) {
                    bmp = runCatching { app.contentResolver.loadThumbnail(Uri.parse(uriOrPath), Size(320, 320), null) }.getOrNull()
                }
            }
            val raw = bmp ?: run {
                if (thumbNegativeCache.size > 256) thumbNegativeCache.clear()
                thumbNegativeCache[key] = SystemClock.uptimeMillis()
                return null
            }
            val maxW = if (isVideo) 480 else 320
            val finalBmp = if (raw.width > maxW && raw.width > 0 && raw.height > 0) {
                val targetH = ((raw.height.toLong() * maxW) / raw.width).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(raw, maxW, targetH, true).also { if (it !== raw) raw.recycle() }
            } else raw
            bmp = finalBmp
            val saved = synchronized(thumbLock) {
                val tmp = File(dir, "$hash.tmp")
                val ok = runCatching {
                    FileOutputStream(tmp).use { fos -> finalBmp.compress(Bitmap.CompressFormat.JPEG, 82, fos) }
                    tmp.isFile && tmp.length() > 256L && (tmp.renameTo(outFile) || run { tmp.copyTo(outFile, overwrite = true); tmp.delete(); true })
                }.getOrDefault(false)
                if (!ok) runCatching { tmp.delete() }
                val all = dir.listFiles()
                if (all != null && all.size > 180) {
                    all.sortedBy { it.lastModified() }.take(40).forEach { runCatching { it.delete() } }
                }
                ok
            }
            return if (saved && outFile.isFile) outFile.absolutePath else null
        } catch (_: Throwable) {
            return null
        } finally {
            runCatching { bmp?.recycle() }
        }
    }
}
