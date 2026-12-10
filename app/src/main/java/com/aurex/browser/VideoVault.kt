package com.aurex.browser

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import androidx.core.content.FileProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

@Immutable
internal data class VaultVideoItem(
    val id: String,
    val title: String,
    val originalName: String,
    val mime: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val hiddenAtMs: Long,
    val vaultFileName: String
) {
    val selectId: Int get() = id.hashCode()
}

internal sealed class VaultHideResult {
    class Hidden(val count: Int) : VaultHideResult()
    class NeedsConsent(val sender: IntentSender, val directCount: Int) : VaultHideResult()
    object Failed : VaultHideResult()
}

/**
 * App-private Hidden & Locked Video Vault (`filesDir/video_vault/`):
 *  - Files are stored inside Android's internal private app directory with opaque `.axv` names
 *    and a `.nomedia` guard: 100% invisible to Gallery, File Managers, MediaStore, and all other video players.
 *  - Because `filesDir` is app-private and `android:allowBackup="false"`, uninstalling Aurex Browser
 *    automatically and permanently deletes every hidden video to protect user privacy.
 *  - Protected by system Biometric / PIN / Pattern / Password (`DeviceAuth`), with a salted SHA-256
 *    fallback PIN only on phones that have no OS screen lock configured.
 */
internal object VideoVault {
    private val VAULT_BAD_CHARS_RE = Regex("[\\\\/:*?\"<>|]")
    private const val DIR_NAME = "video_vault"
    private const val INDEX_FILE = "vault_index.json"
    private const val PREFS = "liquid"
    private const val K_PIN_HASH = "vault_pin_hash_v1"
    private const val K_PIN_SALT = "vault_pin_salt_v1"

    var version by mutableIntStateOf(0)
        private set

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val lock = Any()

    private fun bumpVersion() {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            version++
        } else {
            mainHandler.post { version++ }
        }
    }
    private val thumbCache: LruCache<String, Bitmap> by lazy {
        val cap = when (PerfTier.tier) {
            PerfTier.TIER_LOW -> 4 * 1024 * 1024
            PerfTier.TIER_BALANCED -> 8 * 1024 * 1024
            else -> 10 * 1024 * 1024
        }
        object : LruCache<String, Bitmap>(cap) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }
    }

    /** Staged vault copies waiting for Android 11+ MediaStore delete consent to finish. */
    private data class StagedHide(
        val item: VaultVideoItem,
        val sourceUri: String,
        val sourcePath: String?
    )
    private val pendingStaged = ArrayList<StagedHide>()

    private fun vaultDir(ctx: Context): File {
        val dir = File(ctx.applicationContext.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        val nomedia = File(dir, ".nomedia")
        if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
        return dir
    }

    fun fileOf(ctx: Context, item: VaultVideoItem): File =
        File(vaultDir(ctx), item.vaultFileName)

    fun list(ctx: Context): List<VaultVideoItem> = synchronized(lock) {
        readIndexLocked(ctx)
            .filter { File(vaultDir(ctx), it.vaultFileName).let { f -> f.isFile && f.length() > 0L } }
            .sortedByDescending { it.hiddenAtMs }
    }

    fun count(ctx: Context): Int = list(ctx).size

    private fun readIndexLocked(ctx: Context): MutableList<VaultVideoItem> {
        val f = File(vaultDir(ctx), INDEX_FILE)
        if (!f.isFile) return ArrayList()
        val raw = runCatching { f.readText() }.getOrNull() ?: return ArrayList()
        val out = ArrayList<VaultVideoItem>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val vfn = o.optString("vfn")
                if (id.isBlank() || vfn.isBlank()) continue
                out.add(
                    VaultVideoItem(
                        id = id,
                        title = o.optString("title", "Hidden video"),
                        originalName = o.optString("origName", "video.mp4"),
                        mime = o.optString("mime", "video/mp4").ifBlank { "video/mp4" },
                        sizeBytes = o.optLong("size", 0L),
                        durationMs = o.optLong("dur", 0L),
                        width = o.optInt("w", 0),
                        height = o.optInt("h", 0),
                        hiddenAtMs = o.optLong("at", 0L),
                        vaultFileName = vfn
                    )
                )
            }
        }
        return out
    }

    private fun writeIndexLocked(ctx: Context, items: List<VaultVideoItem>) {
        val dir = vaultDir(ctx)
        val arr = JSONArray()
        for (it in items) {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("title", it.title)
                    .put("origName", it.originalName)
                    .put("mime", it.mime)
                    .put("size", it.sizeBytes)
                    .put("dur", it.durationMs)
                    .put("w", it.width)
                    .put("h", it.height)
                    .put("at", it.hiddenAtMs)
                    .put("vfn", it.vaultFileName)
            )
        }
        val tmp = File(dir, "$INDEX_FILE.tmp")
        val dst = File(dir, INDEX_FILE)
        runCatching {
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(dst)) {
                dst.writeText(arr.toString())
                tmp.delete()
            }
        }
    }

    private fun mimeForVideoName(name: String?): String = when (name.orEmpty().substringAfterLast('.', "").lowercase()) {
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "3gp" -> "video/3gpp"
        "ts" -> "video/mp2t"
        else -> "video/mp4"
    }

    private fun safeExtFrom(name: String?, mime: String?): String {
        val fromName = name.orEmpty().substringAfterLast('.', "").lowercase()
        if (fromName in setOf("mp4", "mkv", "webm", "mov", "m4v", "avi", "3gp", "ts", "flv")) return fromName
        return when {
            mime?.contains("webm", true) == true -> "webm"
            mime?.contains("matroska", true) == true || mime?.contains("mkv", true) == true -> "mkv"
            mime?.contains("quicktime", true) == true -> "mov"
            else -> "mp4"
        }
    }

    private fun probeVideoMeta(file: File, fallbackDur: Long, fallbackW: Int, fallbackH: Int): Triple<Long, Int, Int> {
        if (fallbackDur > 0L && fallbackW > 0 && fallbackH > 0) return Triple(fallbackDur, fallbackW, fallbackH)
        var dur = fallbackDur
        var w = fallbackW
        var h = fallbackH
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(file.absolutePath)
            if (dur <= 0L) dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val rw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rh = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rw > 0 && rh > 0) {
                if (rot % 180 != 0) { w = rh; h = rw } else { w = rw; h = rh }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { mmr.release() }
        }
        return Triple(dur, w, h)
    }

    private fun copyToVaultFile(ctx: Context, uriStr: String, path: String?): File? {
        val dir = vaultDir(ctx)
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val dst = File(dir, "v_$id.axv")
        val ok = runCatching {
            val rawUri = Uri.parse(uriStr)
            val srcFile = path?.let { File(it) }?.takeIf { it.isFile && it.canRead() }
                ?: if (rawUri.scheme.equals("file", true)) rawUri.path?.let { File(it) }?.takeIf { it.isFile && it.canRead() } else null
            val input = if (srcFile != null) FileInputStream(srcFile)
            else ctx.contentResolver.openInputStream(rawUri)
                ?: return@runCatching false
            input.use { ins ->
                FileOutputStream(dst).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            }
            dst.isFile && dst.length() > 0L
        }.getOrDefault(false)
        if (!ok) {
            runCatching { dst.delete() }
            return null
        }
        return dst
    }

    private fun buildItemFromVaultFile(
        file: File,
        title: String,
        originalName: String?,
        mime: String?,
        durMs: Long,
        w: Int,
        h: Int
    ): VaultVideoItem {
        val id = file.nameWithoutExtension.removePrefix("v_")
        val cleanTitle = title.ifBlank { "Hidden video" }.trim()
        val ext = safeExtFrom(originalName, mime)
        val safeOrig = (originalName?.takeIf { it.isNotBlank() } ?: "$cleanTitle.$ext")
            .replace(VAULT_BAD_CHARS_RE, "_")
        val (fDur, fW, fH) = probeVideoMeta(file, durMs, w, h)
        return VaultVideoItem(
            id = id,
            title = cleanTitle,
            originalName = safeOrig,
            mime = mime?.takeIf { it.startsWith("video/", true) } ?: "video/mp4",
            sizeBytes = file.length(),
            durationMs = fDur,
            width = fW,
            height = fH,
            hiddenAtMs = System.currentTimeMillis(),
            vaultFileName = file.name
        )
    }

    /**
     * Moves one or more videos from Aurex Player into the Private Video Vault:
     *  1. Copies each file privately into `filesDir/video_vault/v_<id>.axv`.
     *  2. Deletes the original file/MediaStore entry so it disappears from Gallery & all other video players.
     *  3. If Android 11+ requires OS delete consent, stages the copied items so approval commits them
     *     and cancellation rolls them back cleanly (zero duplicates).
     */
    suspend fun hideEntries(ctx: Context, entries: List<MediaEntry>): VaultHideResult = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val videos = entries.filter { it.isVideo }
        if (videos.isEmpty()) return@withContext VaultHideResult.Failed

        rollbackPending(app)

        val directCommitted = ArrayList<VaultVideoItem>()
        val directScrubUris = ArrayList<String>()
        val directScrubPaths = ArrayList<String>()
        val needConsentUris = ArrayList<Uri>()
        val stagedForConsent = ArrayList<StagedHide>()
        val hasAllFiles = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()

        for (entry in videos) {
            val vFile = copyToVaultFile(app, entry.uri, entry.path) ?: continue
            val origName = entry.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                ?: "${entry.title}.${safeExtFrom(entry.path, entry.mime)}"
            val item = buildItemFromVaultFile(
                file = vFile,
                title = entry.title,
                originalName = origName,
                mime = entry.mime,
                durMs = entry.durationMs,
                w = entry.width,
                h = entry.height
            )
            val rawUri = Uri.parse(entry.uri)
            var deletedNow = false
            if (rawUri.scheme.equals("file", true)) {
                val f = entry.path?.let { File(it) } ?: rawUri.path?.let { File(it) }
                if (f != null && (!f.exists() || f.delete())) {
                    MediaVisibility.onDeleted(app, f, null)
                    deletedNow = true
                }
            } else if (rawUri.scheme.equals("content", true)) {
                if (hasAllFiles) {
                    val f = entry.path?.let { File(it) }
                    val fileGone = f != null && (!f.exists() || f.delete())
                    val rowGone = runCatching { app.contentResolver.delete(rawUri, null, null) > 0 }.getOrDefault(false)
                    if (fileGone && f != null) {
                        runCatching { MediaScannerConnection.scanFile(app, arrayOf(f.absolutePath), null, null) }
                    }
                    deletedNow = fileGone || rowGone
                }
                if (!deletedNow) {
                    deletedNow = runCatching { app.contentResolver.delete(rawUri, null, null) > 0 }.getOrDefault(false)
                }
            }
            if (deletedNow) {
                directCommitted.add(item)
                directScrubUris.add(entry.uri)
                entry.path?.let { directScrubPaths.add(it) }
            } else if (rawUri.scheme.equals("content", true)) {
                needConsentUris.add(rawUri)
                stagedForConsent.add(StagedHide(item, entry.uri, entry.path))
            } else {
                runCatching { vFile.delete() }
            }
        }

        if (directCommitted.isNotEmpty()) {
            commitItems(app, directCommitted, directScrubUris, directScrubPaths)
        }

        if (needConsentUris.isEmpty()) {
            return@withContext if (directCommitted.isNotEmpty()) VaultHideResult.Hidden(directCommitted.size)
            else VaultHideResult.Failed
        }

        if (Build.VERSION.SDK_INT >= 30) {
            val sender = runCatching {
                MediaStore.createDeleteRequest(app.contentResolver, needConsentUris).intentSender
            }.getOrNull()
            if (sender != null) {
                synchronized(lock) {
                    pendingStaged.clear()
                    pendingStaged.addAll(stagedForConsent)
                }
                return@withContext VaultHideResult.NeedsConsent(sender, directCommitted.size)
            }
        } else if (Build.VERSION.SDK_INT == 29) {
            for ((idx, u) in needConsentUris.withIndex()) {
                try {
                    if (app.contentResolver.delete(u, null, null) > 0) {
                        val st = stagedForConsent[idx]
                        commitItems(app, listOf(st.item), listOf(st.sourceUri), listOfNotNull(st.sourcePath))
                        directCommitted.add(st.item)
                    }
                } catch (e: android.app.RecoverableSecurityException) {
                    val rem = stagedForConsent.subList(idx, stagedForConsent.size)
                    synchronized(lock) {
                        pendingStaged.clear()
                        pendingStaged.addAll(rem)
                    }
                    return@withContext VaultHideResult.NeedsConsent(e.userAction.actionIntent.intentSender, directCommitted.size)
                } catch (_: Throwable) {
                }
            }
            if (directCommitted.isNotEmpty()) return@withContext VaultHideResult.Hidden(directCommitted.size)
        }

        stagedForConsent.forEach { runCatching { fileOf(app, it.item).delete() } }
        if (directCommitted.isNotEmpty()) VaultHideResult.Hidden(directCommitted.size)
        else VaultHideResult.Failed
    }

    /** Hides a finished video directly from Aurex Browser's Downloads panel (always silent & instant). */
    suspend fun hideDownload(ctx: Context, downloads: DownloadManager, d: DlItem): Boolean = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        if (d.status != DlStatus.DONE || !d.file.isFile || !MediaTools.isVideoFile(d.file)) return@withContext false
        val uriStr = Uri.fromFile(d.file).toString()
        val vFile = copyToVaultFile(app, uriStr, d.file.absolutePath) ?: return@withContext false
        val item = buildItemFromVaultFile(
            file = vFile,
            title = d.name.substringBeforeLast('.', d.name),
            originalName = d.file.name,
            mime = mimeForVideoName(d.file.name),
            durMs = 0L,
            w = 0,
            h = 0
        )
        commitItems(app, listOf(item), listOf(uriStr), emptyList())
        mainHandler.post {
            downloads.deleteWithFile(d, deleteFile = true)
        }
        true
    }

    fun commitPending(ctx: Context): Int {
        val app = ctx.applicationContext
        val snap = synchronized(lock) {
            val copy = pendingStaged.toList()
            pendingStaged.clear()
            copy
        }
        if (snap.isEmpty()) return 0
        commitItems(
            app,
            snap.map { it.item },
            snap.map { it.sourceUri },
            snap.mapNotNull { it.sourcePath }
        )
        return snap.size
    }

    fun rollbackPending(ctx: Context) {
        val app = ctx.applicationContext
        val snap = synchronized(lock) {
            val copy = pendingStaged.toList()
            pendingStaged.clear()
            copy
        }
        snap.forEach { runCatching { fileOf(app, it.item).delete() } }
    }

    private fun commitItems(ctx: Context, items: List<VaultVideoItem>, scrubUris: List<String>, scrubPaths: List<String>) {
        synchronized(lock) {
            val cur = readIndexLocked(ctx)
            cur.addAll(0, items)
            writeIndexLocked(ctx, cur)
        }
        val uriSet = scrubUris.toSet()
        val pathSet = scrubPaths.toSet()
        if (LocalVideoPip.active && (LocalVideoPip.url in uriSet || (LocalVideoPip.url.startsWith("file:", true) && Uri.parse(LocalVideoPip.url).path in pathSet))) {
            mainHandler.post { if (LocalVideoPip.active) LocalVideoPip.close() }
        }
        MediaHubStore.scrubHiddenVideos(ctx, uriSet, pathSet)
        bumpVersion()
    }

    /** Restores hidden video(s) back to public `Movies/Aurex` so they reappear in Aurex Player & Gallery. */
    suspend fun unhideItems(ctx: Context, items: List<VaultVideoItem>): Int = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        var restored = 0
        val restoredIds = HashSet<String>()
        for (item in items) {
            val srcFile = fileOf(app, item)
            if (!srcFile.isFile) {
                restoredIds.add(item.id)
                continue
            }
            val ok = restoreToPublicMovies(app, srcFile, item)
            if (ok) {
                runCatching { srcFile.delete() }
                thumbCache.remove(item.id)
                restoredIds.add(item.id)
                restored++
            }
        }
        if (restoredIds.isNotEmpty()) {
            synchronized(lock) {
                val next = readIndexLocked(app).filterNot { it.id in restoredIds }
                writeIndexLocked(app, next)
            }
            bumpVersion()
        }
        restored
    }

    private fun restoreToPublicMovies(ctx: Context, srcFile: File, item: VaultVideoItem): Boolean = runCatching {
        val fileName = item.originalName.ifBlank { "${item.title}.mp4" }
        val mime = item.mime.ifBlank { "video/mp4" }
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, mime)
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Aurex")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
                ?: return@runCatching false
            val wrote = runCatching {
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(srcFile).use { ins ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                        out.flush()
                    }
                } ?: return@runCatching false
                true
            }.getOrDefault(false)
            if (!wrote) {
                runCatching { ctx.contentResolver.delete(uri, null, null) }
                return@runCatching false
            }
            val doneCv = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
            ctx.contentResolver.update(uri, doneCv, null, null)
            true
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Aurex")
            if (!dir.exists()) dir.mkdirs()
            val base = fileName.substringBeforeLast('.', fileName)
            val ext = fileName.substringAfterLast('.', "mp4")
            var dst = File(dir, fileName)
            var n = 1
            while (dst.exists()) {
                dst = File(dir, "${base}_$n.$ext")
                n++
            }
            FileInputStream(srcFile).use { ins ->
                FileOutputStream(dst).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val r = ins.read(buf)
                        if (r <= 0) break
                        out.write(buf, 0, r)
                    }
                    out.flush()
                }
            }
            runCatching { MediaScannerConnection.scanFile(ctx, arrayOf(dst.absolutePath), arrayOf(mime), null) }
            dst.isFile && dst.length() > 0L
        }
    }.getOrDefault(false)

    /** Permanently deletes hidden video(s) from the Private Vault (instant, zero OS prompts). */
    suspend fun deleteItems(ctx: Context, items: List<VaultVideoItem>): Int = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val ids = items.map { it.id }.toSet()
        for (item in items) {
            runCatching { fileOf(app, item).delete() }
            thumbCache.remove(item.id)
        }
        synchronized(lock) {
            val next = readIndexLocked(app).filterNot { it.id in ids }
            writeIndexLocked(app, next)
        }
        bumpVersion()
        items.size
    }

    fun peekThumb(id: String): Bitmap? = thumbCache.get(id)

    suspend fun loadThumb(ctx: Context, item: VaultVideoItem): Bitmap? {
        thumbCache.get(item.id)?.let { return it }
        return withContext(Dispatchers.IO) {
            thumbCache.get(item.id)?.let { return@withContext it }
            val f = fileOf(ctx, item)
            if (!f.isFile) return@withContext null
            val mmr = MediaMetadataRetriever()
            val bmp = try {
                mmr.setDataSource(f.absolutePath)
                val raw = mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: mmr.frameAtTime
                raw?.let { scaleDown(it, 320) }
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { mmr.release() }
            }
            if (bmp != null && !bmp.isRecycled) thumbCache.put(item.id, bmp)
            bmp
        }
    }

    /** Clears all in-memory hidden video thumbnails the instant the Vault locks. */
    fun clearThumbCache() {
        runCatching { thumbCache.evictAll() }
    }

    /** Trims in-memory vault thumbnail cache cleanly under Android memory pressure. */
    fun trim(aggressive: Boolean) {
        runCatching {
            if (aggressive) thumbCache.evictAll()
            else thumbCache.trimToSize(2 * 1024 * 1024)
        }
    }

    /** Deletes temporary share copies from app cache so zero hidden video residue remains. */
    fun clearShareCache(ctx: Context) {
        runCatching {
            val dir = File(ctx.applicationContext.cacheDir, "vault_share")
            if (dir.isDirectory) dir.deleteRecursively()
        }
    }

    /**
     * Shares one or more hidden videos via FileProvider using a temporary cache copy with the real
     * video filename/extension (e.g. `.mp4`) inside a `.nomedia`-guarded cache dir so target apps
     * recognize the video properly while Gallery stays 100% blind.
     */
    suspend fun shareItems(ctx: Context, items: List<VaultVideoItem>): Boolean = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext false
        val app = ctx.applicationContext
        val shareDir = File(app.cacheDir, "vault_share")
        runCatching {
            if (shareDir.isDirectory) shareDir.deleteRecursively()
            shareDir.mkdirs()
            File(shareDir, ".nomedia").createNewFile()
        }
        val uris = ArrayList<Uri>(items.size)
        val usedNames = HashSet<String>()
        for (item in items) {
            val srcFile = fileOf(app, item)
            if (!srcFile.isFile || srcFile.length() <= 0L) continue
            val rawName = item.originalName.ifBlank { "${item.title}.mp4" }
                .replace(VAULT_BAD_CHARS_RE, "_")
            val base = rawName.substringBeforeLast('.', rawName)
            val ext = safeExtFrom(rawName, item.mime)
            var candidate = "$base.$ext"
            var n = 1
            while (!usedNames.add(candidate.lowercase())) {
                candidate = "${base}_$n.$ext"
                n++
            }
            val tmpFile = File(shareDir, candidate)
            val copied = runCatching {
                FileInputStream(srcFile).use { ins ->
                    FileOutputStream(tmpFile).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val r = ins.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                        }
                        out.flush()
                    }
                }
                tmpFile.isFile && tmpFile.length() > 0L
            }.getOrDefault(false)
            if (copied) {
                runCatching {
                    FileProvider.getUriForFile(app, "${app.packageName}.files", tmpFile)
                }.getOrNull()?.let { uris.add(it) }
            }
        }
        if (uris.isEmpty()) return@withContext false
        val mime = if (items.size == 1) items[0].mime.ifBlank { "video/*" } else "video/*"
        val chooserTitle = if (items.size == 1) "Share ${items[0].title}" else "Share ${items.size} videos"
        val shareIntent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uris[0])
                clipData = android.content.ClipData.newRawUri(chooserTitle, uris[0])
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = mime
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                val cd = android.content.ClipData.newRawUri(chooserTitle, uris[0])
                for (i in 1 until uris.size) cd.addItem(android.content.ClipData.Item(uris[i]))
                clipData = cd
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        withContext(Dispatchers.Main) {
            runCatching {
                val chooser = Intent.createChooser(shareIntent, chooserTitle).apply {
                    if (ctx !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(chooser)
            }.isSuccess
        }
    }

    private fun scaleDown(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w <= maxDim && h <= maxDim) return src
        val ratio = maxDim.toFloat() / maxOf(w, h).toFloat()
        val nw = (w * ratio).toInt().coerceAtLeast(1)
        val nh = (h * ratio).toInt().coerceAtLeast(1)
        return runCatching { Bitmap.createScaledBitmap(src, nw, nh, true) }.getOrDefault(src)
    }

    fun launchVaultPlayer(ctx: Context, items: List<VaultVideoItem>, startIndex: Int) {
        if (items.isEmpty()) return
        val safeIdx = startIndex.coerceIn(0, items.lastIndex)
        val primary = items[safeIdx]
        val primaryUri = Uri.fromFile(fileOf(ctx, primary)).toString()
        MediaCoordinator.claim(MediaOwner.PLAYER_VIDEO, ctx.applicationContext, suppressCard = true)
        val wantLand = PlayerPrefs.autoLandscape(ctx) &&
            (primary.width <= 0 || primary.height <= 0 || primary.width >= primary.height)
        val i = Intent(ctx, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_VAULT_MODE, true)
            putExtra("url", primaryUri)
            putExtra("title", primary.title)
            putExtra("local", true)
            putExtra("landscape", wantLand)
            if (primary.durationMs > 0L) putExtra("durMs", primary.durationMs)
            if (items.size > 1) {
                val uris = ArrayList<String>(items.size)
                val titles = ArrayList<String>(items.size)
                val sizes = LongArray(items.size)
                items.forEachIndexed { idx, it ->
                    uris.add(Uri.fromFile(fileOf(ctx, it)).toString())
                    titles.add(it.title)
                    sizes[idx] = it.sizeBytes
                }
                putStringArrayListExtra("queueUris", uris)
                putStringArrayListExtra("queueTitles", titles)
                putExtra("queueSizes", sizes)
                putExtra("queueStart", safeIdx)
            }
        }
        val opts = MediaHubStore.playerOpenAnimBundle(ctx, wantLand)
        runCatching { ctx.startActivity(i, opts) }.onFailure { runCatching { ctx.startActivity(i) } }
    }

    // ── Fallback PIN (used ONLY on phones with no OS screen lock) ────────────

    fun hasCustomPin(ctx: Context): Boolean =
        !ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(K_PIN_HASH, null).isNullOrBlank()

    fun setCustomPin(ctx: Context, pin: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { String.format(java.util.Locale.US, "%02x", it) }
        val hash = sha256Hex("$salt:$pin")
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(K_PIN_SALT, salt)
            .putString(K_PIN_HASH, hash)
            .apply()
    }

    fun verifyCustomPin(ctx: Context, pin: String): Boolean {
        val sp = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val salt = sp.getString(K_PIN_SALT, null) ?: return false
        val expected = sp.getString(K_PIN_HASH, null) ?: return false
        return sha256Hex("$salt:$pin") == expected
    }

    private fun sha256Hex(input: String): String =
        MessageDigest.getInstance("SHA-256").digest(input.toByteArray()).joinToString("") { String.format(java.util.Locale.US, "%02x", it) }
}
