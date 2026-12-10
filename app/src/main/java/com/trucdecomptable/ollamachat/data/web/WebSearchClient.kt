package com.trucdecomptable.ollamachat.data.web

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Web search used to augment the model's answers.
 *
 * Two backends:
 *  - Brave Search API when a (free) API key is configured — real web search.
 *  - Bing otherwise (the only engine that lets its results be read without a
 *    key), with the Wikipedia API as a last resort for encyclopedic subjects.
 */
object WebSearchClient {

    data class SearchItem(val title: String, val url: String, val snippet: String)

    /** Where a search actually landed, and what it returned. */
    data class Search(val source: String, val items: List<SearchItem>)

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    suspend fun search(query: String, braveApiKey: String): Result<List<SearchItem>> =
        searchWithSource(query, braveApiKey).map { it.items }

    /**
     * Same search, with the engine that actually answered. The caller used to
     * guess it from the presence of a Brave key and announced "Wikipédia"
     * while the request had gone to Bing.
     */
    suspend fun searchWithSource(query: String, braveApiKey: String): Result<Search> =
        withContext(Dispatchers.IO) {
            try {
                // Ordre : Brave si une clé est configurée, sinon BING (seul moteur
                // qui laisse lire ses résultats sans clé), et Wikipédia en dernier
                // recours pour les sujets encyclopédiques.
                val found = when {
                    braveApiKey.isNotBlank() ->
                        Search("Brave", searchBrave(query, braveApiKey))
                    else -> {
                        val bing = runCatching { BingSearch.rechercher(query) }.getOrElse { emptyList() }
                        if (bing.isNotEmpty()) Search("Bing", PertinenceWiki.pertinents(bing, query))
                        else Search("Wikipédia", PertinenceWiki.pertinents(searchWikipedia(query), query))
                    }
                }
                Result.success(found)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun searchBrave(query: String, apiKey: String): List<SearchItem> {
        val url = "https://api.search.brave.com/res/v1/web/search?q=" +
            java.net.URLEncoder.encode(query, "UTF-8") + "&count=5"
        val req = Request.Builder()
            .url(url)
            .header("X-Subscription-Token", apiKey)
            .header("Accept", "application/json")
            .header("User-Agent", "OllamaChat/1.0 (Android)")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Brave HTTP ${resp.code}")
            val json = JSONObject(resp.body?.string() ?: "{}")
            val web = json.optJSONObject("web") ?: JSONObject()
            val arr = web.optJSONArray("results") ?: JSONArray()
            return (0 until arr.length()).map { i ->
                val item = arr.getJSONObject(i)
                SearchItem(
                    title = item.optString("title", ""),
                    url = item.optString("url", ""),
                    snippet = item.optString("description", ""),
                )
            }
        }
    }

    private fun searchWikipedia(query: String): List<SearchItem> {
        val url = "https://fr.wikipedia.org/w/api.php?action=query&list=search&format=json" +
            "&srlimit=5&srsearch=" + java.net.URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "OllamaChat/1.0 (Android)")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Wikipedia HTTP ${resp.code}")
            val json = JSONObject(resp.body?.string() ?: "{}")
            val arr = json.optJSONObject("query")?.optJSONArray("search") ?: JSONArray()
            val trouves = (0 until arr.length()).map { i ->
                val item = arr.getJSONObject(i)
                val title = item.optString("title", "")
                SearchItem(
                    title = title,
                    url = "https://fr.wikipedia.org/wiki/" +
                        java.net.URLEncoder.encode(title.replace(' ', '_'), "UTF-8"),
                    snippet = item.optString("snippet", "")
                        .replace(Regex("<[^>]+>"), "")
                        .replace("&quot;", "\""),
                )
            }
            // Wikipédia rend toujours « les pages les plus proches » : sur un nom
            // absent de l'encyclopédie il renvoie n'importe quoi (chercher
            // « Fabrice Heuvrard » donne « Xylophone »). Sans ce filtre, le
            // modèle présente cette bouillie comme la réponse à la question.
            return PertinenceWiki.pertinents(trouves, query)
        }
    }
}
