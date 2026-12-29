package com.aurex.browser

import android.media.MediaCodecList
import android.os.Build

object DeviceCaps {
    private const val ALWAYS_OK = 1080
    private val memo = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
    private val decodeMemo = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private fun plainHeight(h: Int): Int = if (h > 0) h % 100_000 else 0

    private fun tierShort(s: Int): Int = when {
        s >= 4300 -> 4320
        s >= 2100 -> 2160
        s >= 1400 -> 1440
        s >= 1000 -> 1080
        s >= 700 -> 720
        s >= 460 -> 480
        s >= 340 -> 360
        s >= 230 -> 240
        else -> 144
    }

    private fun tierLong(l: Int): Int = when {
        l >= 7600 -> 4320
        l >= 3800 -> 2160
        l >= 2500 -> 1440
        l >= 1900 -> 1080
        l >= 1250 -> 720
        l >= 830 -> 480
        l >= 600 -> 360
        l >= 420 -> 240
        else -> 144
    }

    fun tierOf(width: Int, height: Int): Int {
        val h = plainHeight(height)
        if (h <= 0) return 0
        val s = if (width > 0) minOf(width, h) else h
        val l = if (width > 0) maxOf(width, h) else h * 16 / 9
        return maxOf(tierShort(s), tierLong(l))
    }

    private fun mimeOf(vcodec: String): String? = when {
        vcodec.startsWith("avc1") || vcodec.startsWith("h264") -> "video/avc"
        vcodec.startsWith("vp09") || vcodec.startsWith("vp9") -> "video/x-vnd.on2.vp9"
        vcodec.startsWith("av01") -> "video/av01"
        vcodec.startsWith("hev1") || vcodec.startsWith("hvc1") || vcodec.startsWith("hevc") || vcodec.startsWith("h265") -> "video/hevc"
        else -> null
    }

    fun decodesRaw(vcodec: String, width: Int, height: Int, fps: Int, hardwareOnly: Boolean): Boolean {
        val mime = mimeOf(vcodec) ?: return tierOf(width, height) <= ALWAYS_OK
        val h = plainHeight(height)
        if (h <= 0) return true
        val w = if (width > 0) width else h * 16 / 9
        val f = if (fps > 0) fps else 30
        return decodeMemo.getOrPut("$mime:$w:$h:$f:$hardwareOnly") {
            runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                    if (info.isEncoder) return@any false
                    val type = info.supportedTypes.firstOrNull { it.equals(mime, true) } ?: return@any false
                    if (hardwareOnly && Build.VERSION.SDK_INT >= 29 && !info.isHardwareAccelerated) return@any false
                    val v = info.getCapabilitiesForType(type).videoCapabilities ?: return@any false
                    fun ok(a: Int, b: Int): Boolean =
                        v.isSizeSupported(a, b) && (f <= 30 || v.areSizeAndRateSupported(a, b, f.toDouble()))
                    ok(w, h) || ok(h, w)
                }
            }.getOrDefault(false)
        }
    }

    fun supportsHeight(height: Int): Boolean {
        val h = plainHeight(height)
        if (h <= ALWAYS_OK) return true
        return memo.getOrPut(h) { check(h) }
    }

    private fun check(h: Int): Boolean {
        val w = h * 16 / 9
        val mimes = listOf("video/avc", "video/x-vnd.on2.vp9", "video/av01", "video/hevc")
        return runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                if (info.isEncoder) return@any false
                if (Build.VERSION.SDK_INT >= 29 && !info.isHardwareAccelerated) return@any false
                info.supportedTypes.any { t ->
                    mimes.any { it.equals(t, true) } &&
                        info.getCapabilitiesForType(t).videoCapabilities
                            ?.let { it.isSizeSupported(w, h) || it.isSizeSupported(h, w) } == true
                }
            }
        }.getOrDefault(false)
    }
}
