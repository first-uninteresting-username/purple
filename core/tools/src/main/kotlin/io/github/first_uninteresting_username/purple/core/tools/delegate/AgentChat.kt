package io.github.first_uninteresting_username.purple.core.tools.delegate

import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** The API style of the sub-agent's endpoint (PLAN.md "Sub-agent"). */
enum class AgentApi(val wire: String, val label: String, val defaultBaseUrl: String) {
    OpenAiChat("openai_chat", "OpenAI Chat Completions", "https://api.openai.com/v1"),
    OpenAiResponses("openai_responses", "OpenAI Responses", "https://api.openai.com/v1"),
    Anthropic("anthropic", "Anthropic Messages", "https://api.anthropic.com/v1");

    companion object {
        fun of(wire: String?): AgentApi? = entries.firstOrNull { it.wire == wire }
    }
}

/** Where the sub-agent's model lives. A blank [baseUrl] means the API's own; a blank key sends none (local servers). */
data class AgentEndpoint(val api: AgentApi, val baseUrl: String, val model: String, val apiKey: String) {
    val url: String get() = baseUrl.trim().ifBlank { api.defaultBaseUrl }.trimEnd('/') + when (api) {
        AgentApi.OpenAiChat -> "/chat/completions"
        AgentApi.OpenAiResponses -> "/responses"
        AgentApi.Anthropic -> "/messages"
    }

    /** OpenAI's own API takes `prompt_cache_key`; other compatible servers may reject unknown fields. */
    val acceptsCacheKey: Boolean get() = api != AgentApi.Anthropic && url.startsWith("https://api.openai.com/")
}

data class AgentToolCall(val id: String, val name: String, val args: JsonObject)

/** Token use of one request; [cachedInput] = input tokens read from the provider's prompt cache. */
data class AgentUsage(val input: Int, val cachedInput: Int, val cacheWrite: Int, val output: Int)

/** One model turn: what it said, and the tools it wants run (none = it's done). */
data class AgentTurn(val text: String?, val calls: List<AgentToolCall>, val usage: AgentUsage? = null)

/** A tool's result for the model: JSON text, plus an optional JPEG (look_at_screen). */
data class AgentToolOutput(val callId: String, val name: String, val json: String, val image: ByteArray? = null)

class AgentApiException(message: String) : IOException(message)

/**
 * One conversation with the sub-agent's model over plain HTTPS (no SDK): the request history is
 * kept here in the API's own shape, so whatever the model returns (reasoning items, thinking
 * blocks) goes back unchanged.
 *
 * Prompt caching (PLAN.md "Sub-agent"): every request repeats the previous one and appends to it,
 * and the system prompt and tools are fixed for the conversation, so the prefix stays cacheable.
 * Anthropic needs explicit breakpoints: one on the system prompt (tools + system), one on the
 * newest message. OpenAI caches long prefixes by itself; [cacheKey] goes out as
 * `prompt_cache_key` only to OpenAI's own API (other compatible servers may reject the field).
 */
abstract class AgentChat internal constructor(
    protected val endpoint: AgentEndpoint,
    http: OkHttpClient,
    protected val cacheKey: String? = null,
) {
    private val client = http.newBuilder().readTimeout(180, TimeUnit.SECONDS).callTimeout(300, TimeUnit.SECONDS).build()
    protected val json = Json { ignoreUnknownKeys = true }

    /** Sends the conversation so far; the reply is added to it. */
    abstract suspend fun step(): AgentTurn

    /** Results for the calls of the last turn, in order. */
    abstract fun addResults(results: List<AgentToolOutput>)

    /** A user message (the task, or the next message of a text-mode chat). */
    abstract fun addUser(text: String)

    /** An earlier model reply, for seeding a conversation from a transcript. */
    abstract fun addAssistant(text: String)

    /** Where the history is now, for [rollback] when a turn fails halfway (a tool call with no result). */
    abstract fun mark(): Int

    abstract fun rollback(mark: Int)

    /** `prompt_cache_key` only where it's known to be accepted: OpenAI's own API. */
    protected val sendCacheKey: Boolean
        get() = cacheKey != null && endpoint.acceptsCacheKey

    protected fun intOf(o: JsonObject?, vararg path: String): Int {
        var e: JsonElement? = o
        for (k in path) e = (e as? JsonObject)?.get(k)
        return (e as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
    }

    protected abstract fun headers(b: Request.Builder)

    protected suspend fun post(body: JsonObject): JsonObject {
        val req = Request.Builder().url(endpoint.url)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .also(::headers)
            .build()
        val text = client.newCall(req).await().use { r ->
            val t = r.body.string()
            if (!r.isSuccessful) throw AgentApiException("The helper model's API answered ${r.code}: ${errorText(t)}")
            t
        }
        return runCatching { json.parseToJsonElement(text).jsonObject }.getOrElse { throw AgentApiException("The helper model's API sent something that isn't JSON.") }
    }

    private fun errorText(body: String): String = runCatching {
        val o = json.parseToJsonElement(body).jsonObject
        val e = o["error"]
        when (e) {
            is JsonObject -> e["message"]?.jsonPrimitive?.contentOrNull
            is JsonPrimitive -> e.contentOrNull
            else -> null
        } ?: o["message"]?.jsonPrimitive?.contentOrNull
    }.getOrNull() ?: body.take(300)

    protected fun dataUrl(jpeg: ByteArray) = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg)
    protected fun base64(jpeg: ByteArray): String = Base64.getEncoder().encodeToString(jpeg)

    protected fun parseArgs(s: String?): JsonObject =
        runCatching { json.parseToJsonElement(s ?: "{}").jsonObject }.getOrDefault(JsonObject(emptyMap()))

    companion object {
        fun create(endpoint: AgentEndpoint, http: OkHttpClient, system: String, task: String, tools: List<ToolSpec>, cacheKey: String? = null): AgentChat =
            create(endpoint, http, system, tools, cacheKey).also { it.addUser(task) }

        /** An empty conversation: add the first user message (and any earlier turns) yourself. */
        fun create(endpoint: AgentEndpoint, http: OkHttpClient, system: String, tools: List<ToolSpec>, cacheKey: String? = null): AgentChat = when (endpoint.api) {
            AgentApi.OpenAiChat -> OpenAiChatCompletions(endpoint, http, system, tools, cacheKey)
            AgentApi.OpenAiResponses -> OpenAiResponses(endpoint, http, system, tools, cacheKey)
            AgentApi.Anthropic -> AnthropicMessages(endpoint, http, system, tools, cacheKey)
        }

        /** Gemini's OpenAPI-subset schema (`type: OBJECT`) → JSON Schema (`type: object`). */
        fun jsonSchema(e: JsonElement): JsonElement = when (e) {
            is JsonObject -> JsonObject(e.mapValues { (k, v) ->
                if (k == "type" && v is JsonPrimitive && v.isString) JsonPrimitive(v.content.lowercase()) else jsonSchema(v)
            })
            is JsonArray -> JsonArray(e.map(::jsonSchema))
            else -> e
        }
    }
}

private class OpenAiChatCompletions(e: AgentEndpoint, http: OkHttpClient, system: String, private val tools: List<ToolSpec>, key: String?) : AgentChat(e, http, key) {
    private val messages = mutableListOf<JsonObject>(
        buildJsonObject { put("role", "system"); put("content", system) },
    )

    override fun addUser(text: String) { messages += buildJsonObject { put("role", "user"); put("content", text) } }
    override fun addAssistant(text: String) { messages += buildJsonObject { put("role", "assistant"); put("content", text) } }
    override fun mark() = messages.size
    override fun rollback(mark: Int) { while (messages.size > mark) messages.removeAt(messages.lastIndex) }

    override fun headers(b: Request.Builder) {
        if (endpoint.apiKey.isNotBlank()) b.header("Authorization", "Bearer ${endpoint.apiKey}")
    }

    override suspend fun step(): AgentTurn {
        val body = buildJsonObject {
            put("model", endpoint.model)
            put("messages", JsonArray(messages))
            if (sendCacheKey) put("prompt_cache_key", cacheKey)
            if (tools.isNotEmpty()) putJsonArray("tools") {
                tools.forEach { t ->
                    addJsonObject {
                        put("type", "function")
                        putJsonObject("function") { put("name", t.name); put("description", t.description); put("parameters", jsonSchema(t.parameters)) }
                    }
                }
            }
        }
        val o = post(body)
        val msg = o["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
            ?: throw AgentApiException("The helper model sent no message.")
        // Back into the history as it came (minus nulls some servers reject).
        messages += JsonObject(msg.filterValues { it !is kotlinx.serialization.json.JsonNull })
        val calls = msg["tool_calls"]?.jsonArray.orEmpty().map { c ->
            val f = c.jsonObject["function"]!!.jsonObject
            AgentToolCall(c.jsonObject["id"]!!.jsonPrimitive.content, f["name"]!!.jsonPrimitive.content, parseArgs(f["arguments"]?.jsonPrimitive?.contentOrNull))
        }
        val u = o["usage"] as? JsonObject
        val usage = u?.let { AgentUsage(intOf(it, "prompt_tokens"), intOf(it, "prompt_tokens_details", "cached_tokens"), 0, intOf(it, "completion_tokens")) }
        return AgentTurn(msg["content"]?.let { (it as? JsonPrimitive)?.contentOrNull }, calls, usage)
    }

    override fun addResults(results: List<AgentToolOutput>) {
        results.forEach { r -> messages += buildJsonObject { put("role", "tool"); put("tool_call_id", r.callId); put("content", r.json) } }
        // Tool messages carry text only: screenshots follow as a user message.
        results.filter { it.image != null }.forEach { r ->
            messages += buildJsonObject {
                put("role", "user")
                putJsonArray("content") {
                    addJsonObject { put("type", "text"); put("text", "Screenshot from ${r.name} (call ${r.callId}):") }
                    addJsonObject { put("type", "image_url"); putJsonObject("image_url") { put("url", dataUrl(r.image!!)) } }
                }
            }
        }
    }
}

private class OpenAiResponses(e: AgentEndpoint, http: OkHttpClient, private val system: String, private val tools: List<ToolSpec>, key: String?) : AgentChat(e, http, key) {
    private val input = mutableListOf<JsonElement>()

    override fun addUser(text: String) { input += buildJsonObject { put("role", "user"); put("content", text) } }
    override fun addAssistant(text: String) { input += buildJsonObject { put("role", "assistant"); put("content", text) } }
    override fun mark() = input.size
    override fun rollback(mark: Int) { while (input.size > mark) input.removeAt(input.lastIndex) }

    override fun headers(b: Request.Builder) {
        if (endpoint.apiKey.isNotBlank()) b.header("Authorization", "Bearer ${endpoint.apiKey}")
    }

    override suspend fun step(): AgentTurn {
        val body = buildJsonObject {
            put("model", endpoint.model)
            put("instructions", system)
            put("input", JsonArray(input))
            if (sendCacheKey) put("prompt_cache_key", cacheKey)
            if (tools.isNotEmpty()) putJsonArray("tools") {
                tools.forEach { t ->
                    addJsonObject { put("type", "function"); put("name", t.name); put("description", t.description); put("parameters", jsonSchema(t.parameters)) }
                }
            }
        }
        val o = post(body)
        val output = o["output"]?.jsonArray ?: throw AgentApiException("The helper model sent no output.")
        input.addAll(output)
        val calls = mutableListOf<AgentToolCall>()
        val text = StringBuilder()
        output.forEach { item ->
            val i = item.jsonObject
            when (i["type"]?.jsonPrimitive?.contentOrNull) {
                "function_call" -> calls += AgentToolCall(
                    i["call_id"]!!.jsonPrimitive.content, i["name"]!!.jsonPrimitive.content, parseArgs(i["arguments"]?.jsonPrimitive?.contentOrNull),
                )
                "message" -> i["content"]?.jsonArray.orEmpty().forEach { c ->
                    c.jsonObject["text"]?.jsonPrimitive?.contentOrNull?.let { if (text.isNotEmpty()) text.append('\n'); text.append(it) }
                }
            }
        }
        val u = o["usage"] as? JsonObject
        val usage = u?.let { AgentUsage(intOf(it, "input_tokens"), intOf(it, "input_tokens_details", "cached_tokens"), 0, intOf(it, "output_tokens")) }
        return AgentTurn(text.toString().ifBlank { null }, calls, usage)
    }

    override fun addResults(results: List<AgentToolOutput>) {
        results.forEach { r ->
            input += buildJsonObject {
                put("type", "function_call_output")
                put("call_id", r.callId)
                if (r.image == null) put("output", r.json) else putJsonArray("output") {
                    addJsonObject { put("type", "input_text"); put("text", r.json) }
                    addJsonObject { put("type", "input_image"); put("image_url", dataUrl(r.image)) }
                }
            }
        }
    }
}

private class AnthropicMessages(e: AgentEndpoint, http: OkHttpClient, private val system: String, private val tools: List<ToolSpec>, key: String?) : AgentChat(e, http, key) {
    private val messages = mutableListOf<JsonObject>()

    override fun addUser(text: String) { messages += buildJsonObject { put("role", "user"); put("content", text) } }
    override fun addAssistant(text: String) { messages += buildJsonObject { put("role", "assistant"); put("content", text) } }
    override fun mark() = messages.size
    override fun rollback(mark: Int) { while (messages.size > mark) messages.removeAt(messages.lastIndex) }

    /**
     * The newest message with a cache breakpoint on its last block, so the next request reads the
     * whole conversation so far from the cache. Only the copy sent carries it: the history stays
     * as it was (a breakpoint isn't part of the cached prefix, so moving it costs nothing).
     */
    private fun withBreakpoint(m: JsonObject): JsonObject {
        val blocks = when (val c = m["content"]) {
            is JsonPrimitive -> listOf(buildJsonObject { put("type", "text"); put("text", c.content) })
            is JsonArray -> c.map { it.jsonObject }
            else -> return m
        }
        if (blocks.isEmpty()) return m
        val last = JsonObject(blocks.last() + ("cache_control" to EPHEMERAL))
        return JsonObject(m + ("content" to JsonArray(blocks.dropLast(1) + last)))
    }

    override fun headers(b: Request.Builder) {
        if (endpoint.apiKey.isNotBlank()) b.header("x-api-key", endpoint.apiKey)
        b.header("anthropic-version", "2023-06-01")
    }

    override suspend fun step(): AgentTurn {
        val body = buildJsonObject {
            put("model", endpoint.model)
            put("max_tokens", 8192)
            // Tools render before the system prompt: this breakpoint caches both.
            putJsonArray("system") { addJsonObject { put("type", "text"); put("text", system); put("cache_control", EPHEMERAL) } }
            put("messages", JsonArray(messages.dropLast(1) + messages.takeLast(1).map(::withBreakpoint)))
            if (tools.isNotEmpty()) putJsonArray("tools") {
                tools.forEach { t -> addJsonObject { put("name", t.name); put("description", t.description); put("input_schema", jsonSchema(t.parameters)) } }
            }
        }
        val o = post(body)
        val content = o["content"]?.jsonArray ?: throw AgentApiException("The helper model sent no content.")
        messages += buildJsonObject { put("role", "assistant"); put("content", content) }
        val calls = content.mapNotNull { b ->
            val o2 = b.jsonObject
            if (o2["type"]?.jsonPrimitive?.contentOrNull != "tool_use") null
            else AgentToolCall(o2["id"]!!.jsonPrimitive.content, o2["name"]!!.jsonPrimitive.content, o2["input"]?.jsonObject ?: JsonObject(emptyMap()))
        }
        val text = content.mapNotNull { b -> b.jsonObject.takeIf { it["type"]?.jsonPrimitive?.contentOrNull == "text" }?.get("text")?.jsonPrimitive?.contentOrNull }
            .joinToString("\n").ifBlank { null }
        val u = o["usage"] as? JsonObject
        val usage = u?.let {
            AgentUsage(
                intOf(it, "input_tokens") + intOf(it, "cache_read_input_tokens") + intOf(it, "cache_creation_input_tokens"),
                intOf(it, "cache_read_input_tokens"), intOf(it, "cache_creation_input_tokens"), intOf(it, "output_tokens"),
            )
        }
        return AgentTurn(text, calls, usage)
    }

    override fun addResults(results: List<AgentToolOutput>) {
        messages += buildJsonObject {
            put("role", "user")
            putJsonArray("content") {
                results.forEach { r ->
                    addJsonObject {
                        put("type", "tool_result")
                        put("tool_use_id", r.callId)
                        putJsonArray("content") {
                            addJsonObject { put("type", "text"); put("text", r.json) }
                            r.image?.let { img ->
                                addJsonObject {
                                    put("type", "image")
                                    putJsonObject("source") { put("type", "base64"); put("media_type", "image/jpeg"); put("data", base64(img)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val EPHEMERAL = buildJsonObject { put("type", "ephemeral") }

/** OkHttp call as a cancellable suspend call (cancelling the coroutine cancels the request). */
private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response) { _, _, _ -> response.close() }
        override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
    })
}
