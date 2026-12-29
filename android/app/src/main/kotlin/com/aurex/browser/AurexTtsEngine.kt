package com.aurex.browser

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

class AurexTtsEngine(private val ctx: Context, private val onState: (Map<String, Any?>) -> Unit) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pendingOnReady: (() -> Unit)? = null
    private var chunks: List<String> = emptyList()
    private var index = 0
    private var activeUtteranceId = ""
    private var active = false
    private var playing = false
    private var speed = 1.0f
    private var title = ""

    private val hubBackend = object : MediaBackend {
        override val sourceType: MediaSourceType = MediaSourceType.TTS
        override fun play() { mainHandler.post { if (active && !playing) { playing = true; speakCurrent() } } }
        override fun pause() { mainHandler.post { if (active && playing) { playing = false; activeUtteranceId = ""; runCatching { tts?.stop() }; emit() } } }
        override fun toggle() { mainHandler.post { togglePlayPause() } }
        override fun next() { mainHandler.post { skip(1) } }
        override fun prev() { mainHandler.post { skip(-1) } }
        override fun seekTo(posMs: Long) {}
        override fun stop() { mainHandler.post { this@AurexTtsEngine.stop() } }
    }
    init { AurexCentralMediaHub.registerBackend(hubBackend) }
    private fun syncHub() {
        if (!active) {
            AurexCentralMediaHub.stopSource(ctx, MediaSourceType.TTS)
            return
        }
        AurexCentralMediaHub.updateFromSource(
            ctx = ctx,
            sourceType = MediaSourceType.TTS,
            sourceId = "tts",
            title = title.ifBlank { "Read Aloud" },
            artist = "Read Aloud · ${index + 1}/${chunks.size.coerceAtLeast(1)}",
            isPlaying = playing,
            rate = speed,
            canNext = index + 1 < chunks.size,
            canPrev = index > 0,
            isVideo = false,
            isPrivate = false,
            showNotification = true,
            keepAliveWhenPaused = true
        )
    }
    private fun emit() {
        syncHub()
        val map = mapOf("active" to active, "playing" to playing, "index" to index, "total" to chunks.size, "speed" to speed.toDouble(), "title" to title)
        mainHandler.post { onState(map) }
    }
    private fun ensureInit(then: () -> Unit) {
        if (tts != null && ready) { then(); return }
        pendingOnReady = then
        if (tts == null) {
            tts = TextToSpeech(ctx.applicationContext) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    runCatching { tts?.language = Locale.getDefault() }
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            mainHandler.post {
                                if (!active || !playing || utteranceId != activeUtteranceId) return@post
                                if (index + 1 < chunks.size) { index++; speakCurrent() } else stop()
                            }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { mainHandler.post { if (utteranceId == activeUtteranceId) stop() } }
                    })
                    mainHandler.post { val cb = pendingOnReady; pendingOnReady = null; cb?.invoke() }
                } else mainHandler.post { pendingOnReady = null; stop() }
            }
        }
    }
    fun start(articleTitle: String, rawText: String) {
        val clean = WS_RE.replace(rawText, " ").trim()
        if (clean.length < 20) { stop(); return }
        val split = ArrayList<String>()
        val buf = StringBuilder()
        for (s in SENT_RE.split(clean)) {
            if (buf.length + s.length > 320 && buf.isNotEmpty()) { split.add(buf.toString().trim()); buf.clear() }
            if (buf.isNotEmpty()) buf.append(' ')
            buf.append(s)
        }
        if (buf.isNotEmpty()) split.add(buf.toString().trim())
        if (split.isEmpty()) { stop(); return }
        title = articleTitle.ifBlank { "Article" }; chunks = split; index = 0; active = true; playing = true
        emit(); ensureInit { if (active && playing) speakCurrent() }
    }
    private fun speakCurrent() {
        val engine = tts ?: return
        if (!ready || index !in chunks.indices) return
        val uid = "ax_tts_${System.nanoTime()}_$index"
        activeUtteranceId = uid
        runCatching { engine.setSpeechRate(speed); engine.speak(chunks[index], TextToSpeech.QUEUE_FLUSH, Bundle(), uid) }
        emit()
    }
    fun togglePlayPause() {
        if (!active) return
        AurexCentralMediaHub.clearOptimisticHold()
        if (playing) { playing = false; activeUtteranceId = ""; runCatching { tts?.stop() }; emit() }
        else { playing = true; speakCurrent() }
    }
    fun skip(delta: Int) { if (!active || chunks.isEmpty()) return; AurexCentralMediaHub.clearOptimisticHold(); index = (index + delta).coerceIn(0, chunks.lastIndex); if (playing) speakCurrent() else emit() }
    fun setSpeed(nextSpeed: Float) { speed = nextSpeed.coerceIn(0.6f, 2.5f); if (active && playing) speakCurrent() else emit() }
    fun stop() { active = false; playing = false; activeUtteranceId = ""; pendingOnReady = null; chunks = emptyList(); index = 0; runCatching { tts?.stop() }; emit() }
    fun release() { stop(); AurexCentralMediaHub.unregisterBackend(MediaSourceType.TTS, hubBackend); mainHandler.removeCallbacksAndMessages(null); runCatching { tts?.shutdown() }; tts = null; ready = false }
    companion object { private val WS_RE = Regex("\\s+"); private val SENT_RE = Regex("(?<=[.!?।])\\s+") }
}
