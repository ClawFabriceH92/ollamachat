package com.trucdecomptable.ollamachat.data.phone

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

/**
 * Fallback speaker: the phone's own TextToSpeech engine (offline, no server).
 */
class AndroidTts(private val context: Context) {

    private var engine: TextToSpeech? = null
    private var ready = false
    private val mutex = Mutex()

    private suspend fun ensure(): TextToSpeech? = mutex.withLock {
        val current = engine
        if (current != null && ready) return current
        val init = CompletableDeferred<Boolean>()
        val created = TextToSpeech(context) { status -> init.complete(status == TextToSpeech.SUCCESS) }
        val ok = withTimeoutOrNull(8_000) { init.await() } ?: false
        if (!ok) {
            runCatching { created.shutdown() }
            engine = null
            ready = false
            return null
        }
        runCatching { created.setLanguage(Locale.FRANCE) }
        engine = created
        ready = true
        created
    }

    /** Speaks [text]; returns true when playback completed, false when unavailable. */
    suspend fun speak(text: String): Boolean {
        val tts = ensure() ?: return false
        val done = CompletableDeferred<Boolean>()
        val utteranceId = UUID.randomUUID().toString()
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) {
                done.complete(true)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                done.complete(false)
            }

            override fun onError(id: String?, errorCode: Int) {
                done.complete(false)
            }
        })
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f)
        }
        val started = tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        if (started != TextToSpeech.SUCCESS) return false
        // A silent engine is not a spoken answer: the hands-free loop would
        // reopen the microphone on the strength of it.
        return withTimeoutOrNull(300_000) { done.await() } ?: false
    }

    fun stop() {
        runCatching { engine?.stop() }
    }

    fun shutdown() {
        runCatching { engine?.stop() }
        runCatching { engine?.shutdown() }
        engine = null
        ready = false
    }
}
