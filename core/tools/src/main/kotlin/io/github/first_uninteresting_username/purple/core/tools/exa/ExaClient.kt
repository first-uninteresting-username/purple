package io.github.first_uninteresting_username.purple.core.tools.exa

import java.io.IOException
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * Plain HTTPS client for Exa (`/search`, `/contents`, Agent runs over SSE). The key is sent only as
 * the `x-api-key` header. Every billed call is reported to [onUsage] with the cost from the
 * response (`costDollars.total`) or, if absent, from [prices].
 */
class ExaClient(
    private val http: OkHttpClient,
    private val apiKey: () -> String?,
    private val baseUrl: HttpUrl = "https://api.exa.ai/".toHttpUrl(),
    private val prices: ExaPrices = ExaPrices.Default,
    private val onUsage: (ExaUsage) -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonType = "application/json".toMediaType()

    suspend fun search(req: ExaSearchRequest): ExaSearchResponse {
        val body = buildJsonObject {
            put("query", req.query)
            put("type", req.type.wire)
            put("numResults", req.numResults)
            putJsonObject("contents") { put("highlights", true) }
            if (req.type != ExaSearchType.Lite && req.category != null) put("category", req.category)
            if (req.includeDomains.isNotEmpty()) put("includeDomains", strings(req.includeDomains))
            if (req.excludeDomains.isNotEmpty()) put("excludeDomains", strings(req.excludeDomains))
            req.startPublishedDate?.let { put("startPublishedDate", it) }
            req.endPublishedDate?.let { put("endPublishedDate", it) }
        }
        val o = postJson("search", body)
        val kind = if (req.type == ExaSearchType.Lite) ExaCallKind.Lite else ExaCallKind.Auto
        val cost = report(kind, o, if (kind == ExaCallKind.Lite) prices.lite else prices.auto)
        val results = o.arr("results").map { r ->
            val ro = r.jsonObject
            ExaResult(
                url = ro.str("url") ?: ro.str("id").orEmpty(),
                title = ro.str("title"),
                highlights = ro.arr("highlights").mapNotNull { (it as? JsonPrimitive)?.content },
                publishedDate = ro.str("publishedDate"),
                author = ro.str("author"),
                image = ro.str("image"),
            )
        }
        return ExaSearchResponse(o.str("requestId"), results, cost)
    }

    suspend fun contents(urls: List<String>, maxCharacters: Int = 6000): ExaContentsResponse {
        val body = buildJsonObject {
            put("urls", strings(urls))
            putJsonObject("text") { put("maxCharacters", maxCharacters) }
        }
        val o = postJson("contents", body)
        val cost = report(ExaCallKind.Contents, o, prices.contentsPerPage * urls.size)
        val pages = o.arr("results").map { r ->
            val ro = r.jsonObject
            ExaPage(ro.str("url") ?: ro.str("id").orEmpty(), ro.str("title"), ro.str("text").orEmpty())
        }
        val failed = o.arr("statuses").map { it.jsonObject }.filter { it.str("status") != "success" }.mapNotNull { it.str("id") }
        return ExaContentsResponse(pages, failed, cost)
    }

    /** Exa Agent run (`effort: minimal`), streamed; [onSource] sees sources as they're found. */
    suspend fun agentRun(query: String, effort: String = "minimal", onSource: (ExaSource) -> Unit = {}): ExaAgentResult {
        val body = buildJsonObject { put("query", query); put("effort", effort) }
        val request = request("agent/runs", body).newBuilder().header("Accept", "text/event-stream").build()
        return withContext(Dispatchers.IO) {
            execute(request).use { resp ->
                val source = resp.body.source()
                var event: String? = null
                val data = StringBuilder()
                while (true) {
                    val line = source.readUtf8Line() ?: break
                    when {
                        line.isEmpty() -> {
                            val done = event?.let { handleAgentEvent(it, data.toString(), onSource) }
                            if (done != null) return@withContext done
                            event = null
                            data.clear()
                        }
                        line.startsWith(":") -> Unit
                        line.startsWith("event:") -> event = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> {
                            if (data.isNotEmpty()) data.append('\n')
                            data.append(line.removePrefix("data:").trim())
                        }
                    }
                }
                event?.let { handleAgentEvent(it, data.toString(), onSource) }
                    ?: throw ExaException(ExaFailure.AgentFailed, "Exa agent stream ended before the run completed")
            }
        }
    }

    private fun handleAgentEvent(event: String, data: String, onSource: (ExaSource) -> Unit): ExaAgentResult? {
        if (data.isEmpty()) return null
        val o = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return null
        when (event) {
            "agent_run.source.added" -> {
                val s = (o["source"] as? JsonObject) ?: o
                s.str("url")?.let { onSource(ExaSource(it, s.str("title"))) }
            }
            "agent_run.completed" -> {
                val cost = report(ExaCallKind.Agent, o, prices.agentMinimal)
                val output = o["output"] as? JsonObject
                val citations = output?.arr("grounding").orEmpty()
                    .flatMap { (it.jsonObject["citations"] as? JsonArray).orEmpty() }
                    .mapNotNull { c -> c.jsonObject.str("url")?.let { ExaSource(it, c.jsonObject.str("title")) } }
                    .distinctBy { it.url }
                return ExaAgentResult(o.str("id"), stripMarkdown(output?.str("text").orEmpty()), citations, cost)
            }
            "agent_run.failed", "agent_run.cancelled" -> {
                val err = o["error"] as? JsonObject
                throw ExaException(ExaFailure.AgentFailed, "Exa agent run ${o.str("status") ?: "failed"}: ${err?.str("message") ?: "no details"}")
            }
        }
        return null
    }

    private fun report(kind: ExaCallKind, o: JsonObject, fallback: Double): Double {
        val total = ((o["costDollars"] as? JsonObject)?.get("total") as? JsonPrimitive)?.doubleOrNull
        val usage = ExaUsage(kind, total ?: fallback, priced = total != null)
        onUsage(usage)
        return usage.dollars
    }

    /**
     * Checks [key] for free (docs/verify.md (e) "key check"): `POST /search` with an empty body is
     * authenticated before it is validated, so a valid key gets 400 INVALID_REQUEST_BODY and a bad
     * one 401, and nothing is billed. Out of credits (402) may only show on the first real call.
     */
    suspend fun checkKey(key: String): ExaKeyStatus = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(baseUrl.resolve("search")!!)
            .header("x-api-key", key.trim())
            .post("{}".toRequestBody(jsonType))
            .build()
        try {
            http.newCall(request).await().use { resp ->
                when (resp.code) {
                    400, in 200..299 -> ExaKeyStatus.Valid
                    401, 403 -> ExaKeyStatus.Invalid
                    402 -> ExaKeyStatus.OutOfCredits
                    429 -> ExaKeyStatus.RateLimited
                    else -> ExaKeyStatus.ServerError
                }
            }
        } catch (e: IOException) {
            ExaKeyStatus.Network
        }
    }

    private suspend fun postJson(path: String, body: JsonObject): JsonObject = withContext(Dispatchers.IO) {
        execute(request(path, body)).use { resp -> json.parseToJsonElement(resp.body.string()).jsonObject }
    }

    private fun request(path: String, body: JsonObject): Request {
        val key = apiKey()?.takeIf { it.isNotBlank() } ?: throw ExaException(ExaFailure.NoKey, "No Exa API key set")
        return Request.Builder()
            .url(baseUrl.resolve(path)!!)
            .header("x-api-key", key)
            .post(body.toString().toRequestBody(jsonType))
            .build()
    }

    /** Executes with coroutine cancellation; non-2xx responses become [ExaException]. */
    private suspend fun execute(request: Request): Response {
        val resp = try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw ExaException(ExaFailure.Network, "Couldn't reach Exa: ${e.message}", e)
        }
        if (!resp.isSuccessful) {
            val code = resp.code
            resp.close()
            val failure = when (code) {
                401, 403 -> ExaFailure.InvalidKey
                402 -> ExaFailure.OutOfCredits
                429 -> ExaFailure.RateLimited
                in 400..499 -> ExaFailure.BadRequest
                else -> ExaFailure.Server
            }
            throw ExaException(failure, "Exa HTTP $code")
        }
        return resp
    }

    private fun strings(list: List<String>) = JsonArray(list.map(::JsonPrimitive))
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response) { _, r, _ -> r.close() }
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
    })
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.arr(key: String): List<JsonElement> = (this[key] as? JsonArray).orEmpty()

/** Removes Markdown so text can be spoken / captioned (Exa Agent answers contain bold and links). */
fun stripMarkdown(text: String): String = text
    .replace(Regex("""\[([^\]]*)]\([^)]*\)"""), "$1")
    .replace(Regex("""(\*\*|__)(.+?)\1"""), "$2")
    .replace(Regex("""(?<![\w*])[*_](\S(?:.*?\S)?)[*_](?![\w*])"""), "$1")
    .replace(Regex("`([^`]*)`"), "$1")
    .replace(Regex("""(?m)^\s{0,3}#{1,6}\s+"""), "")
    .replace(Regex("""(?m)^\s*[-*+]\s+"""), "")
    .trim()
