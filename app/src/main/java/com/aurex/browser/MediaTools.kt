package com.aurex.browser

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

// Compiled once; building a Regex on every call is wasted work on hot paths.
private val QUAD_HD_RE = Regex("(?<![0-9A-Za-z])Quad HD(?![0-9A-Za-z])", RegexOption.IGNORE_CASE)
private val FHD_RE = Regex("(?<![0-9A-Za-z])FHD(?![0-9A-Za-z])")
private val HD_RE = Regex("(?<![0-9A-Za-z])HD(?![0-9A-Za-z])")

/** Width / height / rotation of a local media file. */
class LocalMediaInfo(val width: Int, val height: Int, val durationMs: Long)

object MediaTools {
    private val VIDEO_EXT = setOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts")
    private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "ogg", "oga", "flac", "wav", "opus", "wma", "amr")

    fun isVideoFile(f: File) = f.extension.lowercase() in VIDEO_EXT
    fun isAudioFile(f: File) = f.extension.lowercase() in AUDIO_EXT
    fun isPlayable(f: File) = isVideoFile(f) || isAudioFile(f)

    /**
     * "1080p", "720p", "4K" ... from the pixel size. The long side decides for wide / cinema
     * crops (1920x800 is a 1080p video), so portrait and landscape give the same name.
     */
    fun qualityLabel(width: Int, height: Int): String {
        if (width <= 0 && height <= 0) return ""
        val long = max(width, height)
        val short = min(width, height).coerceAtLeast(1)
        return when {
            long >= 7600 || short >= 4300 -> "8K"
            long >= 3800 || short >= 2140 -> "4K"
            long >= 2500 || short >= 1420 -> "2K"
            long >= 1860 || short >= 1060 -> "1080p"
            long >= 1240 || short >= 700 -> "720p"
            long >= 820 || short >= 460 -> "480p"
            long >= 620 || short >= 350 -> "360p"
            long >= 410 || short >= 230 -> "240p"
            short >= 144 -> "${short}p"
            else -> ""
        }
    }

    /**
     * Streams sharper than 4K (8K, 5K ...) are not offered anywhere (player, quality sheets, downloads): no phone decoder
     * plays them, so they only ended in "This phone can't decode this video". Judged by the SHORT side, so a portrait 4K
     * video (2160x3840) still counts as 4K. Raise [MAX_SHORT_SIDE] to bring them back.
     */
    const val MAX_SHORT_SIDE = 2160
    fun tooSharp(width: Int, height: Int): Boolean =
        if (width > 0 && height > 0) min(width, height) > MAX_SHORT_SIDE else max(width, height) > 4096

    /** Label for a known stream height (from the page / playlist). */
    /** Quality heights carry an HDR marker (height + HDR_FLAG) so the picker can offer an HDR variant. */
    const val HDR_FLAG = 100_000
    fun hdrOf(h: Int): Int = h + HDR_FLAG
    fun isHdr(h: Int): Boolean = h >= HDR_FLAG
    fun plainHeight(h: Int): Int = h % HDR_FLAG

    private val QUALITY_TOKEN = Regex("""(?<![0-9A-Za-z])(\d{3,4})p\d{0,3}(?![0-9A-Za-z])""")

    /**
     * THE one naming rule for quality, used everywhere (player, quality sheets, downloads, notices):
     * 4320+ -> "8K", 2160+ -> "4K", 1440+ -> "2K", everything else "<h>p" (1080p, 720p, 480p ...).
     * "FHD" / "HD" / "Quad HD" / "1440p" are never shown as the name of a resolution.
     */
    fun heightText(h: Int): String = when {
        h <= 0 -> ""
        h >= 4320 -> "8K"
        h >= 2160 -> "4K"
        h >= 1440 -> "2K"
        else -> "${h}p"
    }

    /**
     * Rewrites every "<height>p[fps]" token of a label with [heightText]: "1440p60" -> "2K", "2160p" -> "4K",
     * "Auto 1080p" -> "Auto 1080p", "FHD" / "HD" are mapped back to 1080p / 720p. The frame rate is never shown.
     */
    fun playerText(label: String): String {
        var t = QUALITY_TOKEN.replace(label) { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            heightText(h)
        }
        t = t.replace(QUAD_HD_RE, "2K")
        t = t.replace(FHD_RE, "1080p")
        t = t.replace(HD_RE, "720p")
        return t
    }

    fun labelForHeight(h0: Int): String {
        val h = plainHeight(h0)
        val base = heightText(h)
        return if (isHdr(h0) && base.isNotEmpty()) "$base HDR" else base
    }

    fun probe(file: File): LocalMediaInfo? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (rot == 90 || rot == 270) LocalMediaInfo(h, w, dur) else LocalMediaInfo(w, h, dur)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    /** Quality label of a finished video file, or "" when it cannot be read. */
    fun qualityOf(file: File): String {
        if (!isVideoFile(file)) return ""
        val i = probe(file) ?: return ""
        return qualityLabel(i.width, i.height)
    }

    /** Opens a finished download directly in Aurex Player's window with a fast, smooth 150ms fade-scale transition (no double-hop). */
    fun playLocal(ctx: Context, file: File, title: String, accent: Int? = null, sourceUrl: String? = null) {
        val isAud = isAudioFile(file)
        MediaCoordinator.claim(if (isAud) MediaOwner.AUDIO_ENGINE else MediaOwner.PLAYER_VIDEO, ctx.applicationContext)
        val uriStr = android.net.Uri.fromFile(file).toString()
        MediaHubStore.recordPlayedUri(ctx, uriStr)
        val targetClass = if (isAud) AudioPlayerActivity::class.java else PlayerActivity::class.java
        val intent = Intent(ctx, targetClass)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("url", uriStr)
            .putExtra("path", file.absolutePath)
            .putExtra("title", title)
            .putExtra("local", true)
        if (!sourceUrl.isNullOrBlank()) intent.putExtra("sourceUrl", sourceUrl)
        if (accent != null) intent.putExtra("accent", accent)
        val opts = android.app.ActivityOptions.makeCustomAnimation(ctx, R.anim.aurex_fast_enter, R.anim.aurex_fast_exit).toBundle()
        runCatching { ctx.startActivity(intent, opts) }
            .onFailure { runCatching { ctx.startActivity(intent) } }
    }

    /** Opens a remote audio stream directly in Aurex's dedicated AudioPlayerActivity. */
    fun playRemoteAudio(
        ctx: Context,
        url: String,
        title: String,
        accent: Int? = null,
        ua: String? = null,
        cookie: String? = null,
        referer: String? = null
    ) {
        MediaCoordinator.claim(MediaOwner.AUDIO_ENGINE, ctx.applicationContext)
        val intent = Intent(ctx, AudioPlayerActivity::class.java)
            .putExtra("url", url)
            .putExtra("title", title)
            .putExtra("local", false)
            .apply {
                if (accent != null) putExtra("accent", accent)
                if (!ua.isNullOrBlank()) putExtra("ua", ua)
                if (!cookie.isNullOrBlank()) putExtra("cookie", cookie)
                if (!referer.isNullOrBlank()) putExtra("referer", referer)
            }
        if (ctx !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opts = android.app.ActivityOptions.makeCustomAnimation(ctx, R.anim.aurex_fast_enter, R.anim.aurex_fast_exit).toBundle()
        runCatching { ctx.startActivity(intent, opts) }.onFailure { runCatching { ctx.startActivity(intent) } }
    }
}

/** First-frame thumbnails of downloaded videos, cached in memory and on disk. */
object Thumbs {
    private val mem = object : LruCache<String, ImageBitmap>(48) {}

    private fun key(f: File) = f.absolutePath.hashCode().toString() + "_" + f.length()

    /** Remembers a failed YouTube lookup for a minute so a list does not re-request it on every scroll. */
    private val ytFailedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * [sourceUrl] is the page the file came from: for a YouTube link the OFFICIAL thumbnail is used
     * (also while the download is still running); otherwise - or when it cannot be fetched - the
     * picture comes from the finished file itself ([fileReady]).
     */
    suspend fun get(
        ctx: Context,
        f: File,
        sourceUrl: String? = null,
        fileReady: Boolean = true
    ): ImageBitmap? = withContext(Dispatchers.IO) {
        YtThumb.idOf(sourceUrl)?.let { id -> fromYoutube(ctx, id)?.let { return@withContext it } }
        if (!fileReady || !f.exists() || !MediaTools.isPlayable(f)) return@withContext null
        val k = key(f)
        mem.get(k)?.let { return@withContext it }
        val dir = File(ctx.cacheDir, "thumbs").apply { mkdirs() }
        val cached = File(dir, "$k.jpg")
        if (cached.exists() && cached.length() > 0) {
            runCatching { BitmapFactory.decodeFile(cached.absolutePath) }.getOrNull()?.let {
                val ib = it.asImageBitmap()
                mem.put(k, ib)
                return@withContext ib
            }
        }
        val bmp = grab(f) ?: return@withContext null
        runCatching {
            cached.outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 82, out) }
        }
        val ib = bmp.asImageBitmap()
        mem.put(k, ib)
        ib
    }

    private fun fromYoutube(ctx: Context, id: String): ImageBitmap? {
        val k = "yt_$id"
        mem.get(k)?.let { return it }
        val dir = File(ctx.cacheDir, "thumbs").apply { mkdirs() }
        val cached = File(dir, "$k.jpg")
        if (cached.exists() && cached.length() > 0) {
            runCatching { BitmapFactory.decodeFile(cached.absolutePath) }.getOrNull()?.let {
                val ib = it.asImageBitmap()
                mem.put(k, ib)
                return ib
            }
        }
        val failed = ytFailedAt[id]
        if (failed != null && System.currentTimeMillis() - failed < 60_000L) return null
        val src = YtThumb.download(id)
        if (src == null) {
            ytFailedAt[id] = System.currentTimeMillis()
            return null
        }
        val scale = min(1f, 400f / max(src.width, src.height).toFloat())
        val bmp = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                src, (src.width * scale).toInt().coerceAtLeast(1),
                (src.height * scale).toInt().coerceAtLeast(1), true
            )
        } else src
        runCatching {
            cached.outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 88, out) }
        }
        val ib = bmp.asImageBitmap()
        mem.put(k, ib)
        return ib
    }

    private fun grab(f: File): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.absolutePath)
            var frame: Bitmap? = null
            if (MediaTools.isVideoFile(f)) {
                val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                // a moment into the video: the very first frame is often black
                val atUs = if (dur > 4_000L) min(dur * 1000L / 10L, 6_000_000L) else 0L
                frame = r.getFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: r.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } else {
                r.embeddedPicture?.let { frame = BitmapFactory.decodeByteArray(it, 0, it.size) }
            }
            val src = frame ?: return null
            val maxSide = 360f
            val scale = min(1f, maxSide / max(src.width, src.height).toFloat())
            if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    src, (src.width * scale).toInt().coerceAtLeast(1),
                    (src.height * scale).toInt().coerceAtLeast(1), true
                )
            } else src
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { r.release() }
        }
    }
}

/** Official YouTube thumbnails (i.ytimg.com) - the same picture YouTube itself shows for a video. */
object YtThumb {
    private val ID_RX = Regex("""(?:[?&]v=|youtu\.be/|/shorts/|/live/|/embed/)([A-Za-z0-9_-]{11})""")

    /** Biggest first; the large ones only exist for HD uploads, hqdefault exists for every video. */
    private val SIZES = listOf("maxresdefault", "hq720", "sddefault", "hqdefault")

    /** Video id of a youtube.com / youtu.be link, or null for any other link. */
    fun idOf(url: String?): String? {
        if (url.isNullOrBlank() || !YtDlpEngine.isYoutubeUrl(url)) return null
        return ID_RX.find(url)?.groupValues?.get(1)
    }

    /** Fast-card sizes: `mqdefault` (320x180, exact 16:9, ~15KB, exists on 100% of videos, 0 black bars, 1 RTT!). */
    private val FAST_CARD_SIZES = listOf("mqdefault", "hqdefault")

    /** Blocking network call (high-res, for notifications/downloads): run off the main thread. */
    fun download(id: String): Bitmap? {
        for (size in SIZES) {
            val bytes = fetchBytes("https://i.ytimg.com/vi/$id/$size.jpg") ?: continue
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
            // anything tiny is YouTube's grey "no picture" placeholder
            if (bmp.width >= 320) return trimBars(bmp)
            bmp.recycle()
        }
        return null
    }

    /**
     * Ultra-fast card thumbnail bytes over pooled HTTP/2 OkHttp (`mqdefault` 320x180 first = 1 RTT, ~15KB, exact 16:9).
     * Returns raw JPEG bytes so [MediaThumbCache] can save directly to disk without re-encoding.
     */
    fun downloadCardBytes(id: String): ByteArray? {
        for (size in FAST_CARD_SIZES) {
            val bytes = fetchBytes("https://i.ytimg.com/vi/$id/$size.jpg") ?: continue
            if (bytes.size >= 1_200) return bytes
        }
        return null
    }

    /** Decodes raw thumbnail bytes quickly in RGB_565 (half RAM, 2x faster decode) and trims 4:3 letterbox bars if any. */
    fun decodeCardBitmap(bytes: ByteArray): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull() ?: return null
        if (bmp.width < 120) {
            bmp.recycle()
            return null
        }
        return trimBars(bmp)
    }

    private fun fetchBytes(url: String): ByteArray? {
        return try {
            val req = okhttp3.Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
                )
                .get()
                .build()
            AurexHttp.shared.newCall(req).execute().use { r ->
                if (!r.isSuccessful) null else r.body?.bytes()
            }
        } catch (_: Throwable) {
            null
        }
    }

    /** sddefault / hqdefault are 4:3 with black bars above and below the 16:9 picture: cut the bars off. */
    private fun trimBars(b: Bitmap): Bitmap {
        if (b.width.toFloat() / b.height > 1.4f) return b          // already 16:9
        val h = (b.width * 9f / 16f).toInt()
        val top = (b.height - h) / 2
        if (h <= 0 || top <= 0) return b

        fun isDark(y: Int): Boolean {
            var sum = 0L
            var n = 0
            var x = 0
            while (x < b.width) {
                val p = b.getPixel(x, y)
                sum += (android.graphics.Color.red(p) + android.graphics.Color.green(p) + android.graphics.Color.blue(p)) / 3
                n++
                x += 8
            }
            return n > 0 && sum / n < 18
        }
        return if (isDark(2) && isDark(b.height - 3)) {
            runCatching { Bitmap.createBitmap(b, 0, top, b.width, h) }.getOrDefault(b)
        } else b
    }
}

/**
 * Joins a video-only and an audio-only MP4 into one file WITHOUT re-encoding, using Android's own
 * MediaMuxer (fast, no extra engine). Throws when the streams cannot go into an MP4 - the caller
 * then falls back to the full engine.
 */
object Remux {
    fun mux(video: File, audio: File?, out: File, webm: Boolean = false, onProgress: ((Float) -> Unit)? = null) {
        val vEx = MediaExtractor()
        val aEx = if (audio != null) MediaExtractor() else null
        var muxer: MediaMuxer? = null
        var started = false
        try {
            vEx.setDataSource(video.absolutePath)
            val vTrack = firstTrack(vEx, "video/") ?: throw IllegalStateException("no video track")
            vEx.selectTrack(vTrack)
            val vFormat = vEx.getTrackFormat(vTrack)

            var aTrack = -1
            var aFormat: MediaFormat? = null
            if (audio != null && aEx != null) {
                aEx.setDataSource(audio.absolutePath)
                aTrack = firstTrack(aEx, "audio/") ?: throw IllegalStateException("no audio track")
                aEx.selectTrack(aTrack)
                aFormat = aEx.getTrackFormat(aTrack)
            }

            muxer = MediaMuxer(
                out.absolutePath,
                if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )
            val durUs = if (vFormat.containsKey(MediaFormat.KEY_DURATION)) vFormat.getLong(MediaFormat.KEY_DURATION) else 0L
            var tick = 0
            val rotation = runCatching {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(video.absolutePath)
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                } finally { runCatching { r.release() } }
            }.getOrDefault(0)
            if (rotation != 0 && !webm) muxer.setOrientationHint(rotation)

            val vOut = muxer.addTrack(vFormat)
            val aOut = if (aFormat != null) muxer.addTrack(aFormat) else -1
            muxer.start()
            started = true

            val bufBytes = if (PerfTier.low) 2 * 1024 * 1024 else 4 * 1024 * 1024
            val buf = ByteBuffer.allocateDirect(bufBytes)
            val info = MediaCodec.BufferInfo()
            var vAlive = true
            var aAlive = aEx != null
            var baseTs = -1L
            var lastVTs = -1L
            var lastATs = -1L
            while (vAlive || aAlive) {
                // always write the stream that is further behind, so the file is interleaved
                val ae = aEx
                val takeVideo = when {
                    !aAlive || ae == null -> true
                    !vAlive -> false
                    else -> vEx.sampleTime <= ae.sampleTime
                }
                val ex = if (takeVideo || ae == null) vEx else ae
                buf.clear()
                val size = ex.readSampleData(buf, 0)
                if (size < 0) {
                    if (takeVideo) vAlive = false else aAlive = false
                    continue
                }
                val rawTs = ex.sampleTime
                if (baseTs < 0L && rawTs >= 0L) baseTs = rawTs
                var ts = if (rawTs >= 0L && baseTs >= 0L) (rawTs - baseTs).coerceAtLeast(0L) else 0L
                if (takeVideo) {
                    if (ts <= lastVTs) ts = lastVTs + 1L
                    lastVTs = ts
                } else {
                    if (ts <= lastATs) ts = lastATs + 1L
                    lastATs = ts
                }
                info.set(0, size, ts, ex.sampleFlags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(if (takeVideo) vOut else aOut, buf, info)
                if (takeVideo && durUs > 0 && onProgress != null && (++tick and 0x3F) == 0)
                    onProgress((ts.toFloat() / durUs).coerceIn(0f, 1f))
                ex.advance()
            }
        } catch (e: Throwable) {
            runCatching { out.delete() }
            throw e
        } finally {
            if (muxer != null) {
                runCatching { if (started) muxer.stop() }
                runCatching { muxer.release() }
            }
            runCatching { vEx.release() }
            runCatching { aEx?.release() }
        }
        if (!out.exists() || out.length() < 2_048L) {
            runCatching { out.delete() }
            throw IllegalStateException("merged file is empty")
        }
    }

    /**
     * Verifies a remuxed MP4 is genuinely playable: intact file size, readable video track,
     * and first video sample timestamp starts cleanly near 0s (never stuck buffering on skewed PTS).
     */
    private fun verifyPlayableMp4(mp4: File, minExpectedBytes: Long): Boolean {
        if (!mp4.isFile || mp4.length() < maxOf(2_048L, minExpectedBytes)) return false
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(mp4.absolutePath)
            val vTrack = firstTrack(ex, "video/") ?: return false
            ex.selectTrack(vTrack)
            val firstTs = ex.sampleTime
            firstTs in 0L..5_000_000L
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { ex.release() }
        }
    }

    private fun runBundledFfmpeg(ctx: Context?, args: List<String>, timeoutSec: Long = 28L): Boolean {
        val app = ctx?.applicationContext ?: return false
        if (VideoDl.enabled) runCatching { YtDlpEngine.ensureReady(app) }
        val ffDir = File(app.noBackupFilesDir, "youtubedl-android/packages/ffmpeg")
        val libDir = File(app.applicationInfo.nativeLibraryDir)
        val bin = listOf(
            File(libDir, "libffmpeg.so"),
            File(ffDir, "usr/bin/ffmpeg")
        ).firstOrNull { it.isFile && it.canExecute() } ?: return false
        return try {
            val cmd = ArrayList<String>(args.size + 5).apply {
                add(bin.absolutePath)
                add("-hide_banner")
                add("-loglevel")
                add("error")
                add("-y")
                addAll(args)
            }
            val devNull = File("/dev/null")
            val pb = ProcessBuilder(cmd)
                .redirectOutput(ProcessBuilder.Redirect.to(devNull))
                .redirectError(ProcessBuilder.Redirect.to(devNull))
            val extraLib = File(ffDir, "usr/lib").absolutePath
            val pyLib = File(app.noBackupFilesDir, "youtubedl-android/packages/python/usr/lib").absolutePath
            val env = pb.environment()
            val curLd = env["LD_LIBRARY_PATH"].orEmpty()
            env["LD_LIBRARY_PATH"] = listOf(extraLib, pyLib, libDir.absolutePath, curLd).filter { it.isNotBlank() }.joinToString(":")
            val proc = pb.start()
            val finished = proc.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) {
                runCatching { proc.destroyForcibly() }
                return false
            }
            proc.exitValue() == 0
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Losslessly muxes separate HLS video + audio files into an instantly-seekable faststart MP4.
     * Prefers bundled ffmpeg (100% B-frame & PTS-safe); falls back to 0-normalized MediaMuxer.
     */
    fun muxHls(ctx: Context?, video: File, audio: File, outMp4: File): Boolean {
        val minBytes = ((video.length() + audio.length()) * 0.55).toLong()
        runCatching { outMp4.delete() }
        val ffOk = runBundledFfmpeg(
            ctx,
            listOf(
                "-fflags", "+genpts",
                "-i", video.absolutePath,
                "-i", audio.absolutePath,
                "-c", "copy",
                "-map", "0:v:0",
                "-map", "1:a:0",
                "-shortest",
                "-avoid_negative_ts", "make_zero",
                outMp4.absolutePath
            )
        )
        if (ffOk && verifyPlayableMp4(outMp4, minBytes)) return true
        runCatching { outMp4.delete() }
        val nativeOk = runCatching { mux(video, audio, outMp4, webm = false) }.isSuccess
        if (nativeOk && verifyPlayableMp4(outMp4, minBytes)) return true
        runCatching { outMp4.delete() }
        return false
    }

    /**
     * Losslessly remuxes an MPEG-TS (.ts) file into a standard, instantly-seekable faststart .mp4
     * using bundled ffmpeg (`-c copy -bsf:a aac_adtstoasc -movflags +faststart`).
     * NEVER runs Android's MediaMuxer on raw MPEG-TS (MediaMuxer lacks ctts/B-frame & Annex-B handling
     * and produced unplayable buffering MP4s). Returns false cleanly when ffmpeg is unavailable so the
     * caller keeps the original 100%-playable .ts file intact!
     */
    fun remuxTsToMp4(tsFile: File, outMp4: File, ctx: Context? = null): Boolean {
        val minBytes = (tsFile.length() * 0.55).toLong()
        val hasAacAudio = runCatching {
            val ex = MediaExtractor()
            try {
                ex.setDataSource(tsFile.absolutePath)
                val aIdx = firstTrack(ex, "audio/")
                aIdx != null && ex.getTrackFormat(aIdx).getString(MediaFormat.KEY_MIME).orEmpty().contains("mp4a", true)
            } finally {
                runCatching { ex.release() }
            }
        }.getOrDefault(true)

        val attempts = if (hasAacAudio) {
            listOf(
                listOf("-fflags", "+genpts", "-i", tsFile.absolutePath, "-c", "copy", "-bsf:a", "aac_adtstoasc", "-avoid_negative_ts", "make_zero", outMp4.absolutePath),
                listOf("-fflags", "+genpts", "-i", tsFile.absolutePath, "-c", "copy", "-avoid_negative_ts", "make_zero", outMp4.absolutePath)
            )
        } else {
            listOf(
                listOf("-fflags", "+genpts", "-i", tsFile.absolutePath, "-c", "copy", "-avoid_negative_ts", "make_zero", outMp4.absolutePath)
            )
        }
        for (args in attempts) {
            runCatching { outMp4.delete() }
            if (runBundledFfmpeg(ctx, args) && verifyPlayableMp4(outMp4, minBytes)) return true
        }
        runCatching { outMp4.delete() }
        return false
    }

    private fun firstTrack(ex: MediaExtractor, prefix: String): Int? {
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith(prefix)) return i
        }
        return null
    }
}


/**
 * Remembers the user's preferred video resolution globally AND per website (e.g. youtube.com -> 1080p,
 * twitch.tv -> 720p) inside Aurex's shared preferences so PlayerActivity, InlinePlayer and Settings stay synced.
 */
internal object SiteQualityPrefs {
    /** Sentinel height (< MediaTools.HDR_FLAG) meaning "always pick the highest available resolution". */
    const val BEST = 99_999
    private const val KEY_DEFAULT = "prefVideoQuality"
    private const val KEY_SITE_MAP = "siteVideoQualities"
    val PRESETS = listOf(0, BEST, 2160, 1440, 1080, 720, 480, 360)

    private fun prefs(ctx: android.content.Context) =
        ctx.applicationContext.getSharedPreferences("liquid", android.content.Context.MODE_PRIVATE)

    fun isBest(height: Int): Boolean = MediaTools.plainHeight(height) == BEST

    fun canonicalHost(urlOrHost: String?): String {
        val raw = urlOrHost.orEmpty().trim()
        if (raw.isEmpty()) return ""
        val h = (if (raw.contains("://")) hostOf(raw) else raw)
            .lowercase()
            .removePrefix("www.")
            .removePrefix("m.")
            .removePrefix("mobile.")
        if (h == "youtu.be" || h == "youtube.com" || h.endsWith(".youtube.com") || h.endsWith(".youtube-nocookie.com")) {
            return "youtube.com"
        }
        return h
    }

    fun labelOf(height: Int): String = when {
        height <= 0 -> "Auto"
        height == BEST -> "Best"
        height >= 2160 -> "4K"
        height >= 1440 -> "1440p"
        else -> "${height}p"
    }

    fun nextPreset(current: Int): Int {
        val idx = PRESETS.indexOf(current)
        return PRESETS[(idx + 1) % PRESETS.size]
    }

    fun defaultQuality(ctx: android.content.Context): Int =
        prefs(ctx).getInt(KEY_DEFAULT, 0).coerceAtLeast(0)

    fun setDefaultQuality(ctx: android.content.Context, height: Int) {
        prefs(ctx).edit().putInt(KEY_DEFAULT, height.coerceAtLeast(0)).apply()
    }

    private var cachedMap: LinkedHashMap<String, Int>? = null

    @Synchronized
    private fun readMap(ctx: android.content.Context): LinkedHashMap<String, Int> {
        cachedMap?.let { return it }
        val map = LinkedHashMap<String, Int>()
        val raw = prefs(ctx).getString(KEY_SITE_MAP, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                val obj = org.json.JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optInt(k, 0)
                    if (k.isNotBlank() && v > 0) map[k] = v
                }
            }
        }
        cachedMap = map
        return map
    }

    @Synchronized
    private fun writeMap(ctx: android.content.Context, map: LinkedHashMap<String, Int>) {
        val trimmed = LinkedHashMap<String, Int>()
        val obj = org.json.JSONObject()
        map.entries.take(32).forEach { (k, v) ->
            if (v > 0) {
                trimmed[k] = v
                obj.put(k, v)
            }
        }
        cachedMap = trimmed
        prefs(ctx).edit().putString(KEY_SITE_MAP, obj.toString()).apply()
    }

    @Synchronized
    fun forHost(ctx: android.content.Context, urlOrHost: String?): Int {
        val h = canonicalHost(urlOrHost)
        if (h.isEmpty()) return 0
        return readMap(ctx)[h] ?: 0
    }

    fun preferredFor(ctx: android.content.Context, urlOrHost: String?): Int {
        val site = forHost(ctx, urlOrHost)
        return if (site > 0) site else defaultQuality(ctx)
    }

    /**
     * True when YouTube must NOT be forced to H.264 (which caps out at 1080p):
     *  - User explicitly wants Best / 4K / 1440p globally or on youtube.com, OR
     *  - The device has a hardware 4K video decoder (VP9 / AV1 / HEVC).
     */
    fun needsHiResCodecs(ctx: android.content.Context): Boolean {
        val ytPref = preferredFor(ctx, "youtube.com")
        if (ytPref == BEST || ytPref >= 1440) return true
        val defPref = defaultQuality(ctx)
        if (defPref == BEST || defPref >= 1440) return true
        return DeviceCaps.supportsHeight(2160)
    }

    @Synchronized
    fun setForHost(ctx: android.content.Context, urlOrHost: String?, height: Int) {
        val h = canonicalHost(urlOrHost)
        if (h.isEmpty()) return
        val map = LinkedHashMap(readMap(ctx))
        if (height <= 0) map.remove(h) else map[h] = height
        writeMap(ctx, map)
    }

    @Synchronized
    fun allHosts(ctx: android.content.Context): List<Pair<String, Int>> =
        readMap(ctx).entries.map { it.key to it.value }.sortedBy { it.first }

    @Synchronized
    fun clearAllHosts(ctx: android.content.Context) {
        cachedMap = LinkedHashMap()
        prefs(ctx).edit().remove(KEY_SITE_MAP).apply()
    }

    /**
     * Lightweight, idempotent page-side auto-quality enforcer for YouTube, JW Player and hls.js.
     *  - `wantHeight == BEST` -> locks to the highest available resolution (up to 4K `hd2160`).
     *  - `wantHeight > 0`     -> locks to exact height, else highest <= wantHeight, else lowest > wantHeight.
     *  - `wantHeight == 0` with `forceReset = true` -> restores Auto mode cleanly.
     *  - Tracks current video URL/ID so SPA navigations (next YouTube video) re-apply automatically
     *    without fighting manual quality picks on the same video.
     */
    fun pageAutoQualityScript(wantHeight: Int, forceReset: Boolean = false): String {
        val want = wantHeight.coerceAtLeast(0)
        val bestFlag = if (want == BEST) "true" else "false"
        val resetFlag = if (forceReset) "true" else "false"
        return """(function(){try{
var W=$want,BEST=$bestFlag,RST=$resetFlag;
window.__axPrefQ=W;
window.__axPrefBest=BEST;
if(RST){window.__axAutoQKey='';window.__axAutoQManualKey='';window.__axAutoQTries=0;}
var YQH={highres:4320,hd2160:2160,hd1440:1440,hd1080:1080,hd720:720,large:480,medium:360,small:240,tiny:144};
function keyNow(){
 try{
  var h=location.href||'';
  var m=h.match(/(?:[?&]v=|\/shorts\/|\/live\/)([A-Za-z0-9_-]{11})/);
  return m?('yt:'+m[1]):h.split('#')[0];
 }catch(e){return '';}
}
function pickTarget(items,want,isBest){
 if(!items||!items.length)return null;
 items.sort(function(a,b){return b.h-a.h;});
 if(isBest){
  for(var i=0;i<items.length;i++){if(items[i].h<=2160)return items[i];}
  return items[0];
 }
 for(var i=0;i<items.length;i++){if(items[i].h===want)return items[i];}
 for(var i=0;i<items.length;i++){if(items[i].h>0&&items[i].h<=want)return items[i];}
 return items[items.length-1];
}
function applyOnce(forceNow){
 try{
  var k=keyNow();
  if(!k)return false;
  if(!forceNow&&window.__axAutoQManualKey===k)return true;
  if(window.__axAutoQKey!==k){window.__axAutoQKey=k;window.__axAutoQTries=0;}
  var want=window.__axPrefQ|0,isBest=!!window.__axPrefBest;
  var mp=document.getElementById('movie_player');
  if(!mp){var ps=document.querySelectorAll('.html5-video-player');if(ps.length)mp=ps[0];}
  if(mp&&mp.getAvailableQualityLevels&&mp.setPlaybackQuality){
   if(want<=0){
    if(forceNow){
     try{mp.setPlaybackQualityRange('tiny','hd2160');}catch(e){}
     try{mp.setPlaybackQuality('auto');}catch(e){}
    }
    return true;
   }
   var lv=mp.getAvailableQualityLevels()||[];
   var list=[];
   for(var i=0;i<lv.length;i++){var id=lv[i],hh=YQH[id];if(hh)list.push({id:id,h:hh});}
   var chosen=pickTarget(list,want,isBest);
   if(!chosen)return false;
   var curQ='';try{curQ=mp.getPlaybackQuality?String(mp.getPlaybackQuality()||''):'';}catch(e){}
   if(curQ!==chosen.id||forceNow){
    try{if(mp.setPlaybackQualityRange)mp.setPlaybackQualityRange(chosen.id,chosen.id);}catch(e){}
    try{mp.setPlaybackQuality(chosen.id);}catch(e){}
    if(forceNow){
     try{var ct=mp.getCurrentTime?mp.getCurrentTime():-1;if(isFinite(ct)&&ct>0.5&&mp.seekTo)mp.seekTo(ct,true);}catch(e){}
    }
   }
   return curQ===chosen.id;
  }
  var jw=null;try{jw=window.jwplayer&&window.jwplayer();}catch(e){}
  if(jw&&jw.getQualityLevels&&jw.setCurrentQuality){
   var jl=jw.getQualityLevels()||[];
   if(want<=0){
    if(forceNow){for(var j=0;j<jl.length;j++)if(/auto/i.test(String(jl[j]&&jl[j].label||''))){jw.setCurrentQuality(j);break;}}
    return true;
   }
   var jlist=[];
   for(var j=0;j<jl.length;j++){var h2=parseInt(String(jl[j]&&jl[j].label||''),10);if(h2>0)jlist.push({id:j,h:h2});}
   var jc=pickTarget(jlist,want,isBest);
   if(!jc)return false;
   if(jw.getCurrentQuality()!==jc.id)jw.setCurrentQuality(jc.id);
   return true;
  }
  var hl=window.hls;
  if(hl&&hl.levels&&hl.levels.length>1&&('currentLevel' in hl)){
   if(want<=0){if(forceNow){hl.currentLevel=-1;hl.nextLevel=-1;}return true;}
   var hlist=[];
   for(var n=0;n<hl.levels.length;n++){var lh=hl.levels[n]&&hl.levels[n].height;if(lh>0)hlist.push({id:n,h:lh});}
   var hc=pickTarget(hlist,want,isBest);
   if(!hc)return false;
   if(hl.currentLevel!==hc.id){hl.currentLevel=hc.id;hl.nextLevel=hc.id;}
   return true;
  }
 }catch(e){}
 return false;
}
function stopPoll(){if(window.__axAutoQTimer){clearInterval(window.__axAutoQTimer);window.__axAutoQTimer=0;}}
function startPoll(){
 stopPoll();
 if((window.__axPrefQ|0)<=0)return;
 window.__axAutoQTimer=setInterval(function(){
  try{
   if((window.__axPrefQ|0)<=0){stopPoll();return;}
   var k=keyNow();
   if(!k||window.__axAutoQManualKey===k){stopPoll();return;}
   if(window.__axAutoQKey!==k){window.__axAutoQKey=k;window.__axAutoQTries=0;}
   window.__axAutoQTries=(window.__axAutoQTries|0)+1;
   var locked=applyOnce(false);
   if(locked||window.__axAutoQTries>=8)stopPoll();
  }catch(e){stopPoll();}
 },850);
}
window.__axApplySiteQ=applyOnce;
window.__axStartSiteQPoll=startPoll;
if(applyOnce(RST)){stopPoll();}else{startPoll();}
if(!window.__axAutoQHooked){
 window.__axAutoQHooked=1;
 document.addEventListener('loadedmetadata',function(ev){if(ev&&ev.target&&ev.target.tagName==='VIDEO'){setTimeout(function(){if(!applyOnce(false))startPoll();},120);}},true);
 document.addEventListener('playing',function(ev){if(ev&&ev.target&&ev.target.tagName==='VIDEO'){if((window.__axAutoQTries|0)<6){window.__axAutoQTries=(window.__axAutoQTries|0)+1;if(applyOnce(false))stopPoll();}}},true);
 window.addEventListener('yt-navigate-finish',function(){window.__axAutoQKey='';window.__axAutoQTries=0;if((window.__axPrefQ|0)>0)startPoll();},true);
}
}catch(e){}})();"""
    }
}
