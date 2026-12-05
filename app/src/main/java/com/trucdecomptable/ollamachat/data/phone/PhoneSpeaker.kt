package com.trucdecomptable.ollamachat.data.phone

import android.content.Context
import java.io.File

/**
 * Speaker for the phone screen: Piper over the LAN first (nicer voice), the
 * phone's own TTS as a fallback so a dead network never mutes the answer.
 */
class PhoneSpeaker(context: Context, cacheDir: File) {

    private val piper = PiperTts(cacheDir)
    private val android = AndroidTts(context)

    /** Returns the engine actually used: "piper", "android" or "aucun". */
    suspend fun say(text: String, piperUrl: String, piperVoice: String, slot: Int = 0): String {
        val spoken = cleanForSpeech(text)
        if (spoken.isBlank()) return "aucun"
        if (piperUrl.isNotBlank()) {
            val audio = piper.synthesize(spoken, piperUrl, piperVoice, slot).getOrNull()
            if (audio != null && piper.play(audio)) return "piper"
        }
        return if (android.speak(spoken)) "android" else "aucun"
    }

    fun stop() {
        piper.stop()
        android.stop()
    }

    fun shutdown() {
        stop()
        android.shutdown()
    }

    companion object {
        /**
         * Markdown and code fences read terribly out loud: strip them before
         * synthesis, and cap the length so a long answer does not turn into a
         * five-minute monologue at the end of a spoken exchange.
         */
        fun cleanForSpeech(text: String): String {
            var t = text
            t = t.replace(Regex("```[\\s\\S]*?```"), " ")
            t = t.replace(Regex("`([^`]*)`"), "$1")
            t = t.replace(Regex("!?\\[([^\\]]*)]\\([^)]*\\)"), "$1")
            t = t.replace(Regex("https?://\\S+"), " ")
            t = t.replace(Regex("[*_#>|~]+"), " ")
            t = t.replace(Regex("\\s+"), " ").trim()
            if (t.length > 900) {
                val cut = t.take(900)
                val lastBreak = cut.lastIndexOfAny(charArrayOf('.', '!', '?', ';', ':'))
                t = if (lastBreak > 200) cut.take(lastBreak + 1) else cut
            }
            return t
        }
    }
}
