package com.aurex.browser

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.drawable.IconCompat
import kotlin.math.abs
import kotlin.math.min

/**
 * Builds full-bleed Android adaptive launcher icons (108dp-proportioned 256x256 bitmaps)
 * for pinned Home Screen shortcuts / standalone Web Apps so launchers (MIUI/HyperOS, Pixel,
 * One UI) mask them cleanly without shrinking or adding a thick white ring.
 */
object AurexShortcutIcon {
    private const val CANVAS_SIZE = 256

    private val DAYBREAK_GRADIENTS = arrayOf(
        intArrayOf(0xFF4DA3FF.toInt(), 0xFF0A6CFF.toInt()),
        intArrayOf(0xFFFF6B5E.toInt(), 0xFFF0322A.toInt()),
        intArrayOf(0xFFFFB340.toInt(), 0xFFFF8A00.toInt()),
        intArrayOf(0xFF5DDB7E.toInt(), 0xFF22B14C.toInt()),
        intArrayOf(0xFF5AD2E8.toInt(), 0xFF1E9DB8.toInt()),
        intArrayOf(0xFF6C6F7A.toInt(), 0xFF3A3C45.toInt()),
        intArrayOf(0xFF7F7DF0.toInt(), 0xFF4745C9.toInt()),
        intArrayOf(0xFFC77DF0.toInt(), 0xFF9340C9.toInt()),
        intArrayOf(0xFFFF7A9C.toInt(), 0xFFF0305F.toInt()),
    )

    fun buildIconBitmap(iconBytes: ByteArray?, title: String, host: String): Bitmap {
        val src = if (iconBytes != null && iconBytes.isNotEmpty()) {
            runCatching { BitmapFactory.decodeByteArray(iconBytes, 0, iconBytes.size) }.getOrNull()
        } else null

        return if (src != null && src.width >= 16 && src.height >= 16) {
            renderFromFavicon(src).also { runCatching { src.recycle() } }
        } else {
            src?.let { runCatching { it.recycle() } }
            renderMonogram(title, host)
        }
    }

    fun buildAdaptiveIcon(iconBytes: ByteArray?, title: String, host: String): IconCompat {
        val bmp = buildIconBitmap(iconBytes, title, host)
        return IconCompat.createWithAdaptiveBitmap(bmp)
    }

    fun buildTaskIconBitmap(iconBytes: ByteArray?, title: String, host: String): Bitmap {
        val full = buildIconBitmap(iconBytes, title, host)
        return runCatching {
            Bitmap.createScaledBitmap(full, 128, 128, true).also {
                if (it !== full) full.recycle()
            }
        }.getOrElse { full }
    }

    private fun renderFromFavicon(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val w = src.width
        val h = src.height
        val edgePoints = listOf(
            0 to 0, (w - 1) to 0, 0 to (h - 1), (w - 1) to (h - 1),
            (w / 2) to 0, (w / 2) to (h - 1), 0 to (h / 2), (w - 1) to (h / 2)
        )
        var opaqueEdges = 0
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        val edgeColors = ArrayList<Int>(edgePoints.size)
        for ((x, y) in edgePoints) {
            val px = src.getPixel(x, y)
            if (Color.alpha(px) >= 220) {
                opaqueEdges++
                rSum += Color.red(px)
                gSum += Color.green(px)
                bSum += Color.blue(px)
                edgeColors.add(px)
            }
        }

        if (opaqueEdges >= 6) {
            // Full-bleed opaque icon (e.g. YouTube red square, X black, Spotify green, or photo)
            val avgR = (rSum / opaqueEdges).toInt()
            val avgG = (gSum / opaqueEdges).toInt()
            val avgB = (bSum / opaqueEdges).toInt()
            val uniformEdge = edgeColors.all { c ->
                abs(Color.red(c) - avgR) <= 28 &&
                    abs(Color.green(c) - avgG) <= 28 &&
                    abs(Color.blue(c) - avgB) <= 28
            }
            if (uniformEdge) {
                // Solid brand background: bleed exact color to 256px and place logo inside adaptive safe zone
                canvas.drawColor(Color.rgb(avgR, avgG, avgB))
                drawCenteredFit(canvas, src, CANVAS_SIZE * 0.64f, paint)
            } else {
                // Multi-color gradient or photo: full-bleed center-crop across the 256px adaptive canvas
                drawCenterCrop(canvas, src, paint)
            }
        } else {
            // Transparent-background logo: pick clean contrasting solid background + center inside safe zone
            val bg = pickContrastBackground(src)
            canvas.drawColor(bg)
            drawCenteredFit(canvas, src, CANVAS_SIZE * 0.50f, paint)
        }
        return out
    }

    private fun pickContrastBackground(src: Bitmap): Int {
        val stepX = maxOf(1, src.width / 16)
        val stepY = maxOf(1, src.height / 16)
        var lumSum = 0.0
        var count = 0
        var y = 0
        while (y < src.height) {
            var x = 0
            while (x < src.width) {
                val px = src.getPixel(x, y)
                if (Color.alpha(px) >= 128) {
                    val lum = (0.299 * Color.red(px) + 0.587 * Color.green(px) + 0.114 * Color.blue(px)) / 255.0
                    lumSum += lum
                    count++
                }
                x += stepX
            }
            y += stepY
        }
        val avgLum = if (count > 0) lumSum / count else 0.5
        return if (avgLum > 0.74) Color.rgb(22, 24, 34) else Color.WHITE
    }

    private fun drawCenteredFit(canvas: Canvas, src: Bitmap, targetMax: Float, paint: Paint) {
        val scale = min(targetMax / src.width.toFloat(), targetMax / src.height.toFloat())
        val dw = src.width * scale
        val dh = src.height * scale
        val left = (CANVAS_SIZE - dw) / 2f
        val top = (CANVAS_SIZE - dh) / 2f
        canvas.drawBitmap(src, null, RectF(left, top, left + dw, top + dh), paint)
    }

    private fun drawCenterCrop(canvas: Canvas, src: Bitmap, paint: Paint) {
        val side = min(src.width, src.height)
        val sx = (src.width - side) / 2
        val sy = (src.height - side) / 2
        canvas.drawBitmap(src, Rect(sx, sy, sx + side, sy + side), Rect(0, 0, CANVAS_SIZE, CANVAS_SIZE), paint)
    }

    private fun renderMonogram(title: String, host: String): Bitmap {
        val cleanHost = host.trim().lowercase().removePrefix("www.").removePrefix("m.")
        var sum = 0
        for (ch in cleanHost) sum += ch.code
        val grad = DAYBREAK_GRADIENTS[abs(sum) % DAYBREAK_GRADIENTS.size]

        val letter = sequenceOf(title.trim(), cleanHost)
            .flatMap { it.asSequence() }
            .firstOrNull { it.isLetterOrDigit() }
            ?.uppercaseChar()
            ?.toString()
            ?: "W"

        val out = Bitmap.createBitmap(CANVAS_SIZE, CANVAS_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, CANVAS_SIZE.toFloat(),
                grad[0], grad[1], Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, CANVAS_SIZE.toFloat(), CANVAS_SIZE.toFloat(), bgPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 96f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val fm = textPaint.fontMetrics
        val baseline = (CANVAS_SIZE / 2f) - ((fm.ascent + fm.descent) / 2f)
        canvas.drawText(letter, CANVAS_SIZE / 2f, baseline, textPaint)
        return out
    }
}
