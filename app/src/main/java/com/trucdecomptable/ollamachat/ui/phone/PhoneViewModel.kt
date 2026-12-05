package com.trucdecomptable.ollamachat.ui.phone

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.trucdecomptable.ollamachat.AppContainer
import com.trucdecomptable.ollamachat.data.ollama.OllamaChatMessage
import com.trucdecomptable.ollamachat.data.phone.HermesClient
import com.trucdecomptable.ollamachat.data.phone.PhoneSpeaker
import com.trucdecomptable.ollamachat.data.phone.VoiceInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * Drives the phone screen: microphone in, agent answer out, spoken back.
 *
 * Order of engines: the Hermes API server first (it is the agent, with its
 * memory and tools), then the configured Ollama server as a plain-model
 * fallback. Voice: Piper on the LAN, then the phone's own TTS.
 */
class PhoneViewModel(private val container: AppContainer) : ViewModel() {

    data class Turn(val fromUser: Boolean, val text: String, val engine: String = "")

    data class UiState(
        val turns: List<Turn> = emptyList(),
        val listening: Boolean = false,
        val thinking: Boolean = false,
        val speaking: Boolean = false,
        val partial: String = "",
        val streaming: String = "",
        val engine: String = "",
        val voice: String = "",
        val error: String? = null,
        val micAvailable: Boolean = true,
    )

    private val settings = container.settings
    private val hermes = HermesClient()
    private val speaker = PhoneSpeaker(
        container.appContext,
        File(container.appContext.cacheDir, "phone").apply { mkdirs() },
    )
    private val voiceInput = VoiceInput(container.appContext)

    private val _state = MutableStateFlow(UiState(micAvailable = voiceInput.isAvailable()))
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** Rolling conversation sent to the model (role to content). */
    private val history = mutableListOf<Pair<String, String>>()
    private var turnJob: Job? = null

    fun onMic() {
        if (_state.value.thinking) return
        if (_state.value.listening) stopListening() else startListening()
    }

    fun startListening() {
        if (_state.value.listening) return
        speaker.stop()
        _state.update { it.copy(listening = true, partial = "", error = null, speaking = false) }
        voiceInput.start(
            language = "fr-FR",
            onPartial = { p -> _state.update { it.copy(partial = p) } },
            onFinal = { text ->
                _state.update { it.copy(partial = "") }
                ask(text)
            },
            onError = { message -> _state.update { it.copy(error = message) } },
            onEnd = { _state.update { it.copy(listening = false) } },
        )
    }

    fun stopListening() {
        voiceInput.stop()
        _state.update { it.copy(listening = false) }
    }

    fun cancelListening() {
        voiceInput.cancel()
        _state.update { it.copy(listening = false, partial = "") }
    }

    fun stopSpeaking() {
        speaker.stop()
        _state.update { it.copy(speaking = false) }
    }

    fun clear() {
        turnJob?.cancel()
        speaker.stop()
        history.clear()
        _state.value = UiState(micAvailable = _state.value.micAvailable)
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    /** Typed input goes through the same pipeline as speech. */
    fun ask(question: String) {
        val text = question.trim()
        if (text.isEmpty() || turnJob?.isActive == true) return
        _state.update {
            it.copy(
                turns = it.turns + Turn(fromUser = true, text = text),
                thinking = true,
                streaming = "",
                engine = "",
                voice = "",
                error = null,
            )
        }
        history += "user" to text
        if (history.size > 24) history.subList(0, history.size - 24).clear()
        val context = history.toList()

        turnJob = viewModelScope.launch {
            val snap = settings.snapshot.first()
            var answer = ""
            var engine = ""
            var failure: String? = null

            if (snap.phoneHermesUrl.isNotBlank()) {
                runCatching {
                    answer = hermes.chat(
                        baseUrl = snap.phoneHermesUrl,
                        apiKey = snap.phoneHermesKey,
                        model = "",
                        messages = context,
                        onDelta = { delta -> _state.update { s -> s.copy(streaming = s.streaming + delta) } },
                    )
                    engine = "Hermes"
                }.onFailure { failure = it.message }
            }

            if (engine.isEmpty() && snap.baseUrl.isNotBlank()) {
                runCatching {
                    val result = container.ollamaClient.chatStream(
                        baseUrl = snap.baseUrl,
                        model = snap.model.ifBlank { "ministral-3:8b" },
                        messages = context.map { (role, content) -> OllamaChatMessage(role, content) },
                        onDelta = { delta -> _state.update { s -> s.copy(streaming = s.streaming + delta) } },
                    )
                    answer = result.fullText
                    engine = "Ollama"
                    if (result.error != null) failure = result.error?.let { e -> e.toString() }
                }.onFailure { failure = it.message }
            }

            if (answer.isBlank()) {
                history.removeAll { it.second == text && it.first == "user" }
                _state.update {
                    it.copy(
                        thinking = false,
                        streaming = "",
                        error = failure?.take(180)
                            ?: "Aucun moteur joignable. Renseigne l'URL Hermes ou Ollama dans les réglages.",
                    )
                }
                return@launch
            }

            history += "assistant" to answer
            _state.update {
                it.copy(
                    turns = it.turns + Turn(fromUser = false, text = answer, engine = engine),
                    thinking = false,
                    streaming = "",
                    engine = engine,
                )
            }

            if (snap.phoneAutoSpeak) {
                _state.update { it.copy(speaking = true) }
                val used = speaker.say(answer, snap.phonePiperUrl, snap.phonePiperVoice)
                _state.update { it.copy(speaking = false, voice = used) }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        voiceInput.destroy()
        speaker.shutdown()
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { PhoneViewModel(container) }
        }
    }
}
