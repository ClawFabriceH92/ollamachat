package com.trucdecomptable.ollamachat.data.phone

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Piper TTS over HTTP (POST {text, voice} -> audio/wav) plus local playback.
 * The service lives on the LAN (see /root/projects/piper-tts on ARGOS).
 */
class PiperTts(private val cacheDir: File) {

    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private var player: MediaPlayer? = null

    suspend fun synthesize(text: String, baseUrl: String, voice: String, slot: Int = 0): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = baseUrl.trim().trimEnd('/')
                require(url.isNotBlank()) { "URL Piper vide" }
                val body = JSONObject()
                    .put("text", text)
                    .put("voice", voice)
                    .toString()
                    .toRequestBody("application/json; charset=utf-8".toMediaType())
                val req = Request.Builder().url("$url/tts").post(body).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val detail = resp.body?.string()?.take(200).orEmpty()
                        error("Piper ${resp.code} $detail")
                    }
                    val out = File(cacheDir, "phone-tts-$slot.wav")
                    val stream = resp.body?.byteStream() ?: error("Réponse Piper vide")
                    stream.use { input -> out.outputStream().use { input.copyTo(it) } }
                    if (out.length() < 1_000) error("Audio Piper vide")
                    out
                }
            }
        }

    /** Plays the file and suspends until playback finishes (or times out). */
    suspend fun play(file: File): Boolean {
        val done = CompletableDeferred<Boolean>()
        main.post {
            // Called directly, not through stop(): that posts another runnable
            // behind this one, which then stops and releases the player
            // created below — every utterance was cut at its first frame.
            stopOnMain()
            val mp = MediaPlayer()
            player = mp
            runCatching {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                mp.setDataSource(file.absolutePath)
                mp.setOnCompletionListener {
                    done.complete(true)
                    releaseOnMain(mp)
                }
                mp.setOnErrorListener { _, _, _ ->
                    done.complete(false)
                    releaseOnMain(mp)
                    true
                }
                mp.prepare()
                mp.start()
            }.onFailure {
                done.complete(false)
                releaseOnMain(mp)
            }
        }
        return withTimeoutOrNull(300_000) { done.await() } ?: run {
            // A silent engine must not leave a player running: release it, and
            // report the failure so the caller can fall back to Android TTS.
            stop()
            false
        }
    }

    fun stop() {
        main.post { stopOnMain() }
    }

    /** Must run on the main thread. */
    private fun stopOnMain() {
        val mp = player
        player = null
        runCatching { mp?.stop() }
        runCatching { mp?.release() }
    }

    /** Releases [mp] only if it is still the current player. */
    private fun releaseOnMain(mp: MediaPlayer) {
        if (player === mp) player = null
        runCatching { mp.release() }
    }
}
