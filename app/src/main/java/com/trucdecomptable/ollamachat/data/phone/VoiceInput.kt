package com.trucdecomptable.ollamachat.data.phone

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Thin wrapper around the platform [SpeechRecognizer].
 *
 * The recognizer must be created, started and released on the main thread, so
 * every call here hops to the main looper instead of trusting the caller.
 */
class VoiceInput(private val context: Context) {

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null

    fun isAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun start(
        language: String,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit,
        onEnd: () -> Unit,
    ) {
        main.post {
            releaseRecognizer()
            val r = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
            if (r == null) {
                onError("Reconnaissance vocale indisponible sur cet appareil")
                onEnd()
                return@post
            }
            recognizer = r
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}

                override fun onPartialResults(partialResults: Bundle?) {
                    partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.let { if (it.isNotBlank()) onPartial(it) }
                }

                override fun onResults(results: Bundle?) {
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                        .trim()
                    if (text.isNotEmpty()) onFinal(text) else onError("Je n'ai rien entendu")
                    onEnd()
                }

                override fun onError(error: Int) {
                    onError(messageFor(error))
                    onEnd()
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            }
            runCatching { r.startListening(intent) }.onFailure {
                onError("Micro indisponible : ${it.message}")
                onEnd()
            }
        }
    }

    /** Stops listening and lets the recognizer deliver its final result. */
    fun stop() {
        main.post { runCatching { recognizer?.stopListening() } }
    }

    fun cancel() {
        main.post { runCatching { recognizer?.cancel() }; releaseRecognizer() }
    }

    fun destroy() {
        main.post { releaseRecognizer() }
    }

    private fun releaseRecognizer() {
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun messageFor(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "Erreur audio"
        SpeechRecognizer.ERROR_CLIENT -> "Micro occupé"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Autorisation micro refusée"
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Reconnaissance hors ligne indisponible (réseau)"
        SpeechRecognizer.ERROR_NO_MATCH -> "Je n'ai rien compris"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Reconnaissance déjà en cours"
        SpeechRecognizer.ERROR_SERVER -> "Service de reconnaissance muet"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Pas de parole détectée"
        else -> "Erreur de reconnaissance ($error)"
    }
}
