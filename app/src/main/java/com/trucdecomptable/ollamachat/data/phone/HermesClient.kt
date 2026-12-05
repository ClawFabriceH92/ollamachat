package com.trucdecomptable.ollamachat.data.phone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Client for the Hermes agent's OpenAI-compatible API server
 * (POST /v1/chat/completions, SSE streaming).
 *
 * This is what makes the phone screen talk to the agent itself — memory,
 * skills and tools included — instead of a bare local model.
 */
class HermesClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(300, TimeUnit.SECONDS)
        .callTimeout(600, TimeUnit.SECONDS)
        .build()

    /**
     * Streams one completion, calling [onDelta] for each piece of text.
     * Returns the whole answer. Throws on any transport or HTTP error so the
     * caller can fall back to the local model.
     */
    suspend fun chat(
        baseUrl: String,
        apiKey: String,
        model: String,
        messages: List<Pair<String, String>>,
        onDelta: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val root = baseUrl.trim().trimEnd('/')
        require(root.isNotBlank()) { "URL Hermes vide" }
        val url = if (root.endsWith("/v1")) "$root/chat/completions" else "$root/v1/chat/completions"

        val arr = JSONArray()
        messages.forEach { (role, content) ->
            arr.put(JSONObject().put("role", role).put("content", content))
        }
        val payload = JSONObject()
            .put("model", model.ifBlank { "hermes-agent" })
            .put("messages", arr)
            .put("stream", true)
            .toString()

        val builder = Request.Builder()
            .url(url)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (apiKey.isNotBlank()) builder.header("Authorization", "Bearer $apiKey")

        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val detail = resp.body?.string()?.take(200).orEmpty()
                error("Hermes ${resp.code} $detail")
            }
            val contentType = resp.header("Content-Type").orEmpty()
            val body = resp.body ?: error("Réponse Hermes vide")

            // Non-streaming servers answer with a plain JSON body.
            if (!contentType.contains("event-stream", ignoreCase = true)) {
                val text = body.string()
                val content = JSONObject(text)
                    .optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
                if (content.isNotBlank()) onDelta(content)
                return@withContext content
            }

            val sb = StringBuilder()
            val source = body.source()
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val chunk = line.removePrefix("data:").trim()
                if (chunk.isEmpty()) continue
                if (chunk == "[DONE]") break
                val delta = runCatching {
                    JSONObject(chunk)
                        .optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("delta")
                        ?.optString("content")
                        .orEmpty()
                }.getOrDefault("")
                if (delta.isNotEmpty()) {
                    sb.append(delta)
                    onDelta(delta)
                }
            }
            sb.toString()
        }
    }
}
