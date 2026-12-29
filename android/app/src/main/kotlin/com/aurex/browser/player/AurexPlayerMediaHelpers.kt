package com.aurex.browser

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import java.io.FileNotFoundException
import java.util.Locale

@OptIn(UnstableApi::class)
internal object AurexPlayerMediaHelpers {
    fun isLocalSource(url: String): Boolean =
        FragFix.localFile(url) != null || url.startsWith("content://", ignoreCase = true)

    fun isNativeYtUa(ua: String): Boolean {
        val low = ua.lowercase(Locale.US)
        return low.contains("com.google.android.apps.youtube") ||
            low.contains("com.google.ios.youtube") ||
            low.contains("com.google.android.youtube")
    }

    fun originFromReferer(referer: String): String {
        val u = runCatching { Uri.parse(referer.trim()) }.getOrNull() ?: return ""
        val scheme = u.scheme?.lowercase(Locale.US).orEmpty()
        val host = u.host.orEmpty()
        if ((scheme != "http" && scheme != "https") || host.isEmpty()) return ""
        val port = u.port
        val defaultPort = port <= 0 || (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        return if (defaultPort) "$scheme://$host" else "$scheme://$host:$port"
    }

    fun headersFor(
        url: String,
        ua: String,
        referer: String,
        origin: String,
        cookie: String,
        omitOrigin: Boolean
    ): Map<String, String> {
        val h = HashMap<String, String>(6)
        val isGv = url.contains("googlevideo.com", ignoreCase = true)
        val dropRef = isGv && isNativeYtUa(ua)
        if (ua.isNotBlank()) h["User-Agent"] = ua
        if (referer.isNotBlank() && !dropRef) {
            h["Referer"] = referer
        }
        if (!omitOrigin && !isGv && !dropRef) {
            val effOrigin = origin.trim().takeIf { it.startsWith("http", true) }
                ?: if (referer.isNotBlank()) originFromReferer(referer) else ""
            if (effOrigin.isNotEmpty()) h["Origin"] = effOrigin
        }
        if (cookie.isNotBlank() && !isGv) h["Cookie"] = cookie
        return h
    }

    fun dataFactory(
        appContext: Context,
        url: String,
        ua: String,
        referer: String,
        origin: String,
        cookie: String,
        omitOrigin: Boolean,
        bypassChunked: Boolean = false
    ): DefaultDataSource.Factory {
        if (isLocalSource(url)) {
            return DefaultDataSource.Factory(appContext)
        }
        val hdrs = headersFor(url, ua, referer, origin, cookie, omitOrigin)
        val http = OkHttpStreamDataSource.Factory(hdrs, hdrs["User-Agent"])
        if (bypassChunked) {
            return DefaultDataSource.Factory(appContext, http)
        }
        val slowNow = NetworkAdvisor.isSlowOrDataSaver(appContext)
        return DefaultDataSource.Factory(
            appContext,
            DataSource.Factory {
                ChunkedDataSource(http.createDataSource(), http, slowNetwork = slowNow)
            }
        )
    }

    fun localExtractorsFactory(): ExtractorsFactory =
        DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )
            .setTsExtractorTimestampSearchBytes(2 * 1024 * 1024)

    fun streamExtractorsFactory(): ExtractorsFactory =
        DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )
            .setTsExtractorTimestampSearchBytes(2 * 1024 * 1024)

    fun streamErrorPolicy(): LoadErrorHandlingPolicy =
        object : DefaultLoadErrorHandlingPolicy(2) {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val ex = loadErrorInfo.exception
                if (ex is HttpDataSource.InvalidResponseCodeException) {
                    return when (ex.responseCode) {
                        408, 429, 500, 502, 503, 504 -> when (loadErrorInfo.errorCount) {
                            1 -> 200L
                            else -> 500L
                        }
                        else -> C.TIME_UNSET
                    }
                }
                if (ex is DataSourceException && ex.reason == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) {
                    return C.TIME_UNSET
                }
                if (ex is ParserException || ex is FileNotFoundException) {
                    return C.TIME_UNSET
                }
                return when (loadErrorInfo.errorCount) {
                    1 -> 200L
                    else -> 500L
                }
            }
        }

    fun isHlsUrl(url: String): Boolean {
        val low = url.lowercase(Locale.US)
        return low.contains(".m3u8") ||
            low.contains("format=m3u8") ||
            low.contains("mpegurl") ||
            low.contains("/master.txt") ||
            low.contains("/playlist.txt") ||
            low.contains("/index-v1") ||
            low.contains("/playlist.m3u")
    }

    fun isDashUrl(url: String): Boolean {
        val low = url.lowercase(Locale.US)
        return low.contains(".mpd") || low.contains("format=mpd") || low.contains("dash+xml")
    }


    fun buildMediaItem(uri: Uri, subtitleUrl: String, mimeType: String?): MediaItem {
        val builder = MediaItem.Builder().setUri(uri)
        if (mimeType != null) builder.setMimeType(mimeType)
        if (subtitleUrl.startsWith("http", true)) {
            val subMime = if (subtitleUrl.contains(".srt", true)) MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT
            val subCfg = MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitleUrl))
                .setMimeType(subMime)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
            builder.setSubtitleConfigurations(listOf(subCfg))
        }
        return builder.build()
    }


    fun findHttpStatusCode(t: Throwable?): Int {
        var cur: Throwable? = t
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is HttpDataSource.InvalidResponseCodeException) return cur.responseCode
            cur = cur.cause
            depth++
        }
        return 0
    }


    fun resBadge(w: Int, h: Int): String {
        val shortSide = if (w > 0 && h > 0) minOf(w, h) else maxOf(w, h)
        return when {
            shortSide >= 2160 -> "2160p"
            shortSide >= 1440 -> "1440p"
            shortSide >= 1080 -> "1080p"
            shortSide >= 720 -> "720p"
            shortSide >= 480 -> "480p"
            shortSide >= 360 -> "360p"
            shortSide > 0 -> "${shortSide}p"
            else -> ""
        }
    }

    fun langLabel(code: String?, fallback: String): String {
        val raw = code?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("und", true) || raw.equals("zxx", true) || raw.equals("mul", true)) return fallback
        val base = raw.lowercase(Locale.US).replace('_', '-').substringBefore('-')
        val isoMap = mapOf(
            "hin" to "Hindi", "hi" to "Hindi",
            "eng" to "English", "en" to "English",
            "tam" to "Tamil", "ta" to "Tamil",
            "tel" to "Telugu", "te" to "Telugu",
            "kan" to "Kannada", "kn" to "Kannada",
            "mal" to "Malayalam", "ml" to "Malayalam",
            "ben" to "Bengali", "bn" to "Bengali",
            "mar" to "Marathi", "mr" to "Marathi",
            "guj" to "Gujarati", "gu" to "Gujarati",
            "pan" to "Punjabi", "pa" to "Punjabi",
            "urd" to "Urdu", "ur" to "Urdu",
            "jpn" to "Japanese", "ja" to "Japanese",
            "kor" to "Korean", "ko" to "Korean",
            "spa" to "Spanish", "es" to "Spanish",
            "fra" to "French", "fre" to "French", "fr" to "French",
            "deu" to "German", "ger" to "German", "de" to "German",
            "rus" to "Russian", "ru" to "Russian",
            "ara" to "Arabic", "ar" to "Arabic",
            "zho" to "Chinese", "chi" to "Chinese", "zh" to "Chinese",
            "por" to "Portuguese", "pt" to "Portuguese",
            "ita" to "Italian", "it" to "Italian",
            "tur" to "Turkish", "tr" to "Turkish",
            "ind" to "Indonesian", "id" to "Indonesian",
            "vie" to "Vietnamese", "vi" to "Vietnamese",
            "tha" to "Thai", "th" to "Thai",
        )
        isoMap[base]?.let { return it }
        return runCatching {
            val loc = Locale.forLanguageTag(raw)
            loc.getDisplayLanguage(Locale.ENGLISH).ifBlank { raw.uppercase(Locale.US) }
        }.getOrDefault(raw.uppercase(Locale.US))
    }

}
