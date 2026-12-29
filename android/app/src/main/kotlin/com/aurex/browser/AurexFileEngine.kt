package com.aurex.browser

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

object AurexFileEngine {

    fun installApk(ctx: Context, path: String): Boolean {
        val f = File(path)
        if (!f.isFile) return false
        return runCatching {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun saveEditedImage(
        ctx: Context,
        sourcePath: String,
        topFrac: Double,
        bottomFrac: Double,
        strokes: List<Map<String, Any>>,
        saveToGallery: Boolean,
        asJpg: Boolean = false
    ): Map<String, Any> {
        val srcFile = File(sourcePath)
        if (!srcFile.isFile) return mapOf("ok" to false, "error" to "Screenshot file missing")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(srcFile.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth > 0 && bounds.outHeight > 0 && ((bounds.outWidth / sample) > 2160 || ((bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample)) > 16_000_000L)) sample *= 2
        var orig: Bitmap? = BitmapFactory.decodeFile(srcFile.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 }) ?: return mapOf("ok" to false, "error" to "Could not decode image")
        var outBmp: Bitmap? = null
        return try {
            val src = orig ?: return mapOf("ok" to false, "error" to "Could not decode image")
            val w = src.width; val h = src.height
            val y0 = (h * topFrac.coerceIn(0.0, 0.9)).toInt()
            val y1 = (h * bottomFrac.coerceIn(0.1, 1.0)).toInt().coerceAtLeast(y0 + 32).coerceAtMost(h)
            val cropH = (y1 - y0).coerceAtLeast(1)
            val dst = Bitmap.createBitmap(w, cropH, Bitmap.Config.ARGB_8888); outBmp = dst
            val canvas = Canvas(dst); canvas.drawBitmap(src, 0f, -y0.toFloat(), null)
            src.recycle(); orig = null

            for (st in strokes) {
                val colorVal = (st["color"] as? Number)?.toInt() ?: Color.RED
                val widthFrac = (st["width"] as? Number)?.toFloat() ?: 0.008f
                val alpha = (st["alpha"] as? Number)?.toInt() ?: 255
                @Suppress("UNCHECKED_CAST")
                val pts = (st["points"] as? List<Map<String, Any>>) ?: continue
                if (pts.size < 2) continue
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = colorVal
                    this.alpha = alpha.coerceIn(40, 255)
                    style = Paint.Style.STROKE
                    strokeWidth = (w * widthFrac).coerceAtLeast(4f)
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                val path = Path()
                pts.forEachIndexed { i, pt ->
                    val px = ((pt["x"] as? Number)?.toFloat() ?: 0f) * w
                    val py = ((pt["y"] as? Number)?.toFloat() ?: 0f) * h - y0
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                canvas.drawPath(path, paint)
            }

            val outDir = File(ctx.cacheDir, "shots").apply { mkdirs() }
            val ext = if (asJpg) "jpg" else "png"
            val outName = "Aurex_Shot_${System.currentTimeMillis()}.$ext"
            val outFile = File(outDir, outName)
            val fmt = if (asJpg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
            FileOutputStream(outFile).use { fos -> dst.compress(fmt, if (asJpg) 90 else 92, fos) }

            if (saveToGallery) {
                exportImageToGallery(ctx, outFile, outName)
            }
            mapOf("ok" to true, "path" to outFile.absolutePath, "name" to outName)
        } catch (e: Throwable) {
            mapOf("ok" to false, "error" to (e.message ?: "Save failed"))
        } finally {
            runCatching { outBmp?.recycle() }
            runCatching { orig?.recycle() }
        }
    }

    fun exportImageToGallery(ctx: Context, file: File, displayName: String): Boolean {
        if (!file.isFile) return false
        return runCatching {
            val app = ctx.applicationContext
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Images.Media.MIME_TYPE, when (displayName.substringAfterLast('.', "").lowercase(Locale.US)) { "jpg", "jpeg" -> "image/jpeg"; "webp" -> "image/webp"; else -> "image/png" })
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Aurex")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = app.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return@runCatching false
                app.contentResolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { inp -> inp.copyTo(out, 64 * 1024) }
                } ?: return@runCatching false
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                app.contentResolver.update(uri, done, null, null)
                true
            } else {
                val picDir = File(app.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Aurex").apply { mkdirs() }
                file.copyTo(File(picDir, displayName), overwrite = true)
                true
            }
        }.getOrDefault(false)
    }
}
