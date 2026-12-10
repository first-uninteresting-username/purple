package io.github.first_uninteresting_username.purple.core.live.catalog

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

data class LiveModel(val id: String, val displayName: String?)

/** A prebuilt voice from `GET /v1beta/voices` (docs/verify.md (c)); no preview audio. */
data class Voice(
    val id: String,
    val displayName: String,
    val languageCode: String?,
    val regionCode: String? = null,
    val accent: String? = null,
    val gender: String? = null,
    val description: String? = null,
)

class CatalogException(val kind: Kind, message: String) : IOException(message) {
    enum class Kind { InvalidKey, RateLimited, Network, Server }
}

/**
 * Gemini REST lookups for settings (PLAN.md "Models", "Voice"): Live-capable models (also the
 * cheapest way to validate a key) and the prebuilt voice list.
 */
class GeminiCatalog(
    private val http: OkHttpClient,
    private val baseUrl: HttpUrl = "https://generativelanguage.googleapis.com/".toHttpUrl(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun liveModels(apiKey: String): List<LiveModel> = pages(apiKey, "v1beta/models", emptyMap(), "nextPageToken") { page ->
        page.arr("models").map { it.jsonObject }
            .filter { m -> m.arr("supportedGenerationMethods").any { (it as? JsonPrimitive)?.content == "bidiGenerateContent" } }
            .mapNotNull { m -> m.str("name")?.removePrefix("models/")?.let { LiveModel(it, m.str("displayName")) } }
    }

    suspend fun voices(apiKey: String): List<Voice> = pages(apiKey, "v1beta/voices", mapOf("type" to "prebuilt"), "next_page_token") { page ->
        page.arr("voices").map { it.jsonObject }.mapNotNull { v ->
            val id = v.str("id") ?: return@mapNotNull null
            Voice(
                id = id,
                displayName = v.str("display_name") ?: v.str("displayName") ?: id,
                languageCode = v.str("language_code") ?: v.str("languageCode"),
                regionCode = v.str("region_code") ?: v.str("regionCode"),
                accent = v.str("accent")?.takeIf { it.isNotBlank() },
                gender = v.str("gender")?.takeIf { it.isNotBlank() },
                description = v.str("description")?.takeIf { it.isNotBlank() },
            )
        }
    }

    private suspend fun <T> pages(
        apiKey: String,
        path: String,
        query: Map<String, String>,
        nextKey: String,
        parse: (JsonObject) -> List<T>,
    ): List<T> = withContext(Dispatchers.IO) {
        val out = mutableListOf<T>()
        var token: String? = null
        repeat(MAX_PAGES) {
            val url = baseUrl.newBuilder().addPathSegments(path).apply {
                query.forEach { (k, v) -> addQueryParameter(k, v) }
                addQueryParameter("pageSize", "1000")
                token?.let { addQueryParameter("pageToken", it) }
            }.build()
            val page = get(url, apiKey)
            out += parse(page)
            token = page.str(nextKey)?.takeIf { it.isNotEmpty() } ?: return@withContext out
        }
        out
    }

    private fun get(url: HttpUrl, apiKey: String): JsonObject {
        val request = Request.Builder().url(url).header("x-goog-api-key", apiKey).build()
        val response = try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            throw CatalogException(CatalogException.Kind.Network, e.message ?: "network error")
        }
        response.use { r ->
            val body = r.body.string()
            if (r.isSuccessful) return json.parseToJsonElement(body).jsonObject
            val message = runCatching { json.parseToJsonElement(body).jsonObject["error"]?.jsonObject?.str("message") }.getOrNull() ?: "HTTP ${r.code}"
            val kind = when {
                "API_KEY_INVALID" in body || "API key not valid" in body || r.code == 401 || r.code == 403 -> CatalogException.Kind.InvalidKey
                r.code == 429 -> CatalogException.Kind.RateLimited
                else -> CatalogException.Kind.Server
            }
            throw CatalogException(kind, message)
        }
    }

    private companion object {
        const val MAX_PAGES = 10
    }
}

/** Voice picker search: every word must match some field (name, language, region, accent, gender, description). */
object VoiceSearch {
    fun filter(voices: List<Voice>, query: String): List<Voice> {
        val words = query.lowercase().split(' ', ',').filter { it.isNotBlank() }
        if (words.isEmpty()) return voices
        return voices.filter { v ->
            val fields = listOfNotNull(v.id, v.displayName, v.languageCode, v.regionCode, v.accent, v.gender, v.description).map { it.lowercase() }
            words.all { w -> fields.any { f -> if (w.length <= 2) f == w || f.split(' ', ',', '-').contains(w) else w in f } }
        }
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.arr(key: String): List<kotlinx.serialization.json.JsonElement> = (this[key] as? JsonArray) ?: emptyList()
