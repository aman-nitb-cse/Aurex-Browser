package com.aurex.browser

import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Rich custom notification cards (small + expanded) for Android 7–15 and OEM shades,
 * paired with crisp cached rounded-badge thumbnails and async video thumbnail loading.
 */
object NotifCardHelper {
    data class PillAction(val label: String, val pi: PendingIntent)

    private val badgeCache = object : LruCache<String, Bitmap>(48) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }
    private val thumbCache = object : LruCache<String, Bitmap>(24) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }
    private val failedKeys = ConcurrentHashMap<String, Long>()
    private val inFlight = ConcurrentHashMap<String, MutableList<(Bitmap) -> Unit>>()
    private val thumbExecutor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun peekThumb(key: String): Bitmap? {
        if (key.isBlank()) return null
        return thumbCache.get(key)?.takeIf { !it.isRecycled }
    }

    fun loadThumbAsync(
        ctx: Context,
        url: String,
        localPath: String = "",
        widthPx: Int = 220,
        heightPx: Int = 152,
        cornerRadiusPx: Float = 24f,
        onReady: (Bitmap) -> Unit
    ) {
        val key = url.trim().ifBlank { localPath.trim() }
        if (key.isEmpty()) return
        peekThumb(key)?.let {
            mainHandler.post { onReady(it) }
            return
        }
        val failedAt = failedKeys[key]
        if (failedAt != null && System.currentTimeMillis() - failedAt < 60_000L) return

        var shouldFetch = false
        val callbacks = inFlight.compute(key) { _, existing ->
            if (existing != null) {
                existing.add(onReady)
                existing
            } else {
                shouldFetch = true
                mutableListOf(onReady)
            }
        }
        if (!shouldFetch || callbacks == null) return

        val app = ctx.applicationContext
        thumbExecutor.execute {
            val raw = runCatching {
                when {
                    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true) ->
                        fetchHttpBitmap(url, widthPx, heightPx)
                    localPath.isNotBlank() ->
                        extractLocalVideoFrame(app, localPath)
                    else -> null
                } ?: if (localPath.isNotBlank() && url.isNotBlank()) extractLocalVideoFrame(app, localPath) else null
            }.getOrNull()

            val rounded = if (raw != null && !raw.isRecycled) {
                val out = runCatching { centerCropRounded(raw, widthPx, heightPx, cornerRadiusPx) }.getOrNull()
                if (out != null && out !== raw) runCatching { raw.recycle() }
                out
            } else null

            val waiters = inFlight.remove(key) ?: emptyList()
            if (rounded != null) {
                failedKeys.remove(key)
                thumbCache.put(key, rounded)
                mainHandler.post {
                    waiters.forEach { cb -> runCatching { cb(rounded) } }
                }
            } else {
                failedKeys[key] = System.currentTimeMillis()
            }
        }
    }

    private fun fetchHttpBitmap(urlStr: String, reqW: Int, reqH: Int): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 5000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            }
            if (conn.responseCode !in 200..299) return null
            val baos = ByteArrayOutputStream()
            conn.inputStream.use { inp ->
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > 2 * 1024 * 1024) return null
                    baos.write(buf, 0, n)
                }
            }
            val bytes = baos.toByteArray()
            if (bytes.isEmpty()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= reqW && bounds.outHeight / (sample * 2) >= reqH) {
                sample *= 2
            }
            BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            )
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun extractLocalVideoFrame(ctx: Context, path: String): Bitmap? {
        val mmr = MediaMetadataRetriever()
        return try {
            if (path.startsWith("content://", ignoreCase = true)) {
                mmr.setDataSource(ctx, Uri.parse(path))
            } else {
                val f = File(path)
                if (!f.isFile || f.length() < 1024L) return null
                mmr.setDataSource(f.absolutePath)
            }
            mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun centerCropRounded(src: Bitmap, dstW: Int, dstH: Int, radius: Float): Bitmap {
        val out = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val scale = maxOf(dstW.toFloat() / src.width.coerceAtLeast(1), dstH.toFloat() / src.height.coerceAtLeast(1))
        val dx = (dstW - src.width * scale) * 0.5f
        val dy = (dstH - src.height * scale) * 0.5f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        shader.setLocalMatrix(matrix)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            this.shader = shader
        }
        canvas.drawRoundRect(RectF(0f, 0f, dstW.toFloat(), dstH.toFloat()), radius, radius, paint)
        return out
    }

    @Synchronized
    fun badge(ctx: Context, key: String, iconRes: Int, startColor: Int, endColor: Int): Bitmap {
        badgeCache.get(key)?.let { if (!it.isRecycled) return it }
        val size = 128
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), startColor, endColor, Shader.TileMode.CLAMP)
        }
        val r = size * 0.28f
        c.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), r, r, paint)
        ContextCompat.getDrawable(ctx, iconRes)?.mutate()?.let { d ->
            val pad = (size * 0.24f).toInt()
            d.setBounds(pad, pad, size - pad, size - pad)
            d.setTint(0xFFFFFFFF.toInt())
            d.draw(c)
        }
        badgeCache.put(key, bmp)
        return bmp
    }

    fun small(
        ctx: Context,
        thumb: Bitmap,
        title: String,
        sub: String,
        progress: Int,
        indeterminate: Boolean,
        showBar: Boolean,
        roundIconRes: Int,
        roundPi: PendingIntent?
    ): RemoteViews {
        val v = RemoteViews(ctx.packageName, R.layout.notif_card_small)
        v.setImageViewBitmap(R.id.thumb, thumb)
        v.setTextViewText(R.id.title, title)
        v.setTextViewText(R.id.sub, sub)
        if (showBar) {
            v.setViewVisibility(R.id.bar, View.VISIBLE)
            v.setProgressBar(R.id.bar, 100, progress.coerceIn(0, 100), indeterminate)
        } else {
            v.setViewVisibility(R.id.bar, View.GONE)
        }
        if (roundPi != null) {
            v.setViewVisibility(R.id.btn, View.VISIBLE)
            v.setImageViewResource(R.id.btn, roundIconRes)
            v.setInt(R.id.btn, "setColorFilter", 0xFFFFFFFF.toInt())
            v.setOnClickPendingIntent(R.id.btn, roundPi)
        } else {
            v.setViewVisibility(R.id.btn, View.GONE)
        }
        return v
    }

    fun big(
        ctx: Context,
        thumb: Bitmap,
        title: String,
        sub: String,
        progress: Int,
        indeterminate: Boolean,
        showBar: Boolean,
        primary: PillAction?,
        secondary: PillAction?
    ): RemoteViews {
        val v = RemoteViews(ctx.packageName, R.layout.notif_card_big)
        v.setImageViewBitmap(R.id.thumb, thumb)
        v.setTextViewText(R.id.title, title)
        v.setTextViewText(R.id.sub, sub)
        if (showBar) {
            v.setViewVisibility(R.id.bar, View.VISIBLE)
            v.setProgressBar(R.id.bar, 100, progress.coerceIn(0, 100), indeterminate)
        } else {
            v.setViewVisibility(R.id.bar, View.GONE)
        }
        if (primary == null && secondary == null) {
            v.setViewVisibility(R.id.actions, View.GONE)
        } else {
            v.setViewVisibility(R.id.actions, View.VISIBLE)
            if (primary != null) {
                v.setViewVisibility(R.id.btn_a, View.VISIBLE)
                v.setTextViewText(R.id.btn_a, primary.label)
                v.setOnClickPendingIntent(R.id.btn_a, primary.pi)
            } else {
                v.setViewVisibility(R.id.btn_a, View.GONE)
            }
            if (secondary != null) {
                v.setViewVisibility(R.id.btn_b, View.VISIBLE)
                v.setTextViewText(R.id.btn_b, secondary.label)
                v.setOnClickPendingIntent(R.id.btn_b, secondary.pi)
            } else {
                v.setViewVisibility(R.id.btn_b, View.GONE)
            }
        }
        return v
    }
}
