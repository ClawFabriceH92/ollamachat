package com.trucdecomptable.ollamachat.ui.phone

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.trucdecomptable.ollamachat.AppContainer
import com.trucdecomptable.ollamachat.data.ollama.OllamaChatMessage
import com.trucdecomptable.ollamachat.data.phone.DecoupePhrases
import com.trucdecomptable.ollamachat.data.phone.HermesClient
import com.trucdecomptable.ollamachat.data.phone.PhoneSpeaker
import com.trucdecomptable.ollamachat.data.phone.VoiceInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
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
 *
 * Hands-free keeps the call going: once the answer has been spoken, the
 * microphone reopens on its own. The answer is synthesised sentence by
 * sentence while the model is still generating, so sound starts early.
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
        val handsFree: Boolean = true,
        val model: String = "",
        val models: List<String> = emptyList(),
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
    private var speechJob: Job? = null
    private var silenceJob: Job? = null

    /** Spoken answers stay short: this is a call, not a report. */
    private val vocalPrompt = (
        "Tu parles à voix haute au téléphone. Réponds en français, en deux phrases " +
            "maximum, sans liste, sans markdown, sans emoji, sans formule d'accueil."
        )

    init {
        viewModelScope.launch {
            settings.snapshot.collect { snap ->
                _state.update { it.copy(handsFree = snap.phoneHandsFree, model = snap.phoneModel) }
            }
        }
        refreshModels()
    }

    /** Installed models on the configured Ollama server, for the top picker. */
    fun refreshModels() {
        viewModelScope.launch {
            val snap = settings.snapshot.first()
            if (snap.baseUrl.isBlank()) return@launch
            container.ollamaClient.listModels(snap.baseUrl)
                .onSuccess { list ->
                    _state.update { s -> s.copy(models = list.map { it.name }.sorted()) }
                }
        }
    }

    fun setModel(model: String) {
        _state.update { it.copy(model = model) }
        viewModelScope.launch { settings.setPhoneModel(model) }
    }

    fun toggleHandsFree() {
        val next = !_state.value.handsFree
        _state.update { it.copy(handsFree = next) }
        viewModelScope.launch { settings.setPhoneHandsFree(next) }
        if (!next) stopListening()
    }

    fun onMic() {
        if (_state.value.thinking) return
        if (_state.value.listening) stopListening() else startListening()
    }

    fun startListening() {
        if (_state.value.listening) return
        speaker.stop()
        speechJob?.cancel()
        _state.update { it.copy(listening = true, partial = "", error = null, speaking = false) }
        voiceInput.start(
            language = "fr-FR",
            onPartial = { p ->
                _state.update { it.copy(partial = p) }
                // Filet de silence : Android attend 1 a 2 s apres la derniere
                // syllabe avant de rendre son resultat final. On prend la main
                // des 900 ms de silence pour rendre la reponse plus vive.
                silenceJob?.cancel()
                silenceJob = viewModelScope.launch {
                    delay(900)
                    val dit = _state.value.partial.trim()
                    if (dit.length >= 3) {
                        voiceInput.cancel()
                        _state.update { it.copy(listening = false, partial = "") }
                        ask(dit)
                    }
                }
            },
            onFinal = { text ->
                silenceJob?.cancel()
                _state.update { it.copy(partial = "") }
                if (text.isNotBlank()) ask(text)
            },
            onError = { message ->
                // Une erreur de reconnaissance ne casse pas la boucle :
                // l'utilisateur relance d'un appui sur le micro.
                _state.update { it.copy(error = message, listening = false) }
            },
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
        speechJob?.cancel()
        speaker.stop()
        _state.update { it.copy(speaking = false) }
    }

    fun clear() {
        turnJob?.cancel()
        speechJob?.cancel()
        speaker.stop()
        history.clear()
        _state.value = UiState(
            micAvailable = _state.value.micAvailable,
            handsFree = _state.value.handsFree,
            model = _state.value.model,
            models = _state.value.models,
        )
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    /** Typed input goes through the same pipeline as speech. */
    fun ask(question: String) {
        val text = question.trim()
        if (text.isEmpty() || turnJob?.isActive == true) return
        stopListening()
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
        if (history.size > 12) history.subList(0, history.size - 12).clear()
        val context = listOf("system" to vocalPrompt) + history.toList()

        turnJob = viewModelScope.launch {
            val snap = settings.snapshot.first()

            // Synthèse en flux : chaque phrase part dès qu'elle est complète.
            val queue = Channel<String>(Channel.UNLIMITED)
            var slot = 0
            speechJob = launch {
                var usedVoice = ""
                for (phrase in queue) {
                    if (!snap.phoneAutoSpeak) continue
                    _state.update { s -> s.copy(speaking = true) }
                    val used = speaker.say(phrase, snap.phonePiperUrl, snap.phonePiperVoice, slot++)
                    if (used != "aucun") usedVoice = used
                }
                _state.update { s -> s.copy(speaking = false, voice = usedVoice) }
            }

            var buffer = ""
            var segment = ""
            var premierSegment = false
            val emit: (String) -> Unit = { delta ->
                buffer += delta
                _state.update { s -> s.copy(streaming = s.streaming + delta) }
                val (phrases, reste) = DecoupePhrases.decouper(buffer)
                buffer = reste
                for (phrase in phrases) {
                    segment += phrase + " "
                    // Premiere phrase seule pour demarrer vite, puis des
                    // segments plus longs : la voix garde son intonation.
                    if (!premierSegment || segment.length >= 170) {
                        queue.trySend(segment.trim())
                        segment = ""
                        premierSegment = true
                    }
                }
            }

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
                        onDelta = emit,
                    )
                    engine = "Hermes"
                }.onFailure { failure = it.message }
            }

            if (engine.isEmpty() && snap.baseUrl.isNotBlank()) {
                runCatching {
                    val modele = snap.phoneModel.ifBlank {
                        snap.model.ifBlank { "ministral-3:8b" }
                    }
                    val result = container.ollamaClient.chatStream(
                        baseUrl = snap.baseUrl,
                        model = modele,
                        messages = context.map { (role, content) -> OllamaChatMessage(role, content) },
                        onDelta = emit,
                    )
                    answer = result.fullText
                    engine = "Ollama"
                    if (result.error != null) failure = result.error?.let { e -> e.toString() }
                }.onFailure { failure = it.message }
            }

            // Reste du texte, sans ponctuation finale.
            DecoupePhrases.resteFinal(buffer)?.let { segment += it }
            if (segment.isNotBlank()) queue.trySend(segment.trim())
            queue.close()

            if (answer.isBlank()) {
                speechJob?.cancel()
                history.removeAll { it.second == text && it.first == "user" }
                _state.update {
                    it.copy(
                        thinking = false,
                        streaming = "",
                        speaking = false,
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

            // Attendre la fin de la lecture avant de rouvrir le micro : sinon la
            // reconnaissance capte la voix de l'assistant.
            speechJob?.join()

            if (_state.value.handsFree && snap.phoneAutoSpeak && !_state.value.listening) {
                delay(350)
                startListening()
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        voiceInput.destroy()
        speaker.stop()
        speaker.shutdown()
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = viewModelFactory {
            initializer { PhoneViewModel(container) }
        }
    }
}
