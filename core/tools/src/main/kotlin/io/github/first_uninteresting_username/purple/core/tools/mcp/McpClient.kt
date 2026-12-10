package io.github.first_uninteresting_username.purple.core.tools.mcp

import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** A tool a server offers (`tools/list`). */
data class McpTool(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val readOnly: Boolean,
    val destructive: Boolean,
)

class McpException(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { Unauthorized, Network, Protocol, ToolError }
}

/**
 * Minimal MCP client over Streamable HTTP (PLAN.md "MCP"), on OkHttp instead of the Kotlin SDK
 * (which would add Ktor as a second HTTP stack for four calls). Speaks 2025-11-25 (initialize +
 * `Mcp-Session-Id`) and falls back to the stateless 2026-07-28 revision when the server has no
 * `initialize`. Every request carries `MCP-Protocol-Version` and the same version in `_meta`.
 * Responses may be JSON or an SSE stream; the response with our id is used.
 */
class McpClient(
    private val http: OkHttpClient,
    private val url: String,
    /** Full `Authorization` header value (e.g. "Bearer …"), from the encrypted key store. */
    private val authorization: String?,
    private val clientName: String = "Purple",
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val ids = AtomicLong(0)
    @Volatile private var sessionId: String? = null
    @Volatile var protocolVersion: String = LEGACY_VERSION
        private set
    @Volatile private var initialized = false

    suspend fun connect() {
        if (initialized) return
        try {
            request("initialize", buildJsonObject {
                put("protocolVersion", LEGACY_VERSION)
                putJsonObject("capabilities") {}
                putJsonObject("clientInfo") { put("name", clientName); put("version", "1") }
            }).let { r -> (r["protocolVersion"] as? JsonPrimitive)?.content?.let { protocolVersion = it } }
            notify("notifications/initialized")
        } catch (e: McpException) {
            if (e.kind != McpException.Kind.Protocol) throw e
            protocolVersion = STATELESS_VERSION // no initialize on this server: stateless revision
        }
        initialized = true
    }

    suspend fun listTools(): List<McpTool> {
        connect()
        val tools = mutableListOf<McpTool>()
        var cursor: String? = null
        do {
            val r = request("tools/list", buildJsonObject { cursor?.let { put("cursor", it) } })
            (r["tools"] as? JsonArray).orEmpty().forEach { t ->
                val o = t.jsonObject
                val ann = o["annotations"] as? JsonObject
                tools += McpTool(
                    name = (o["name"] as? JsonPrimitive)?.content ?: return@forEach,
                    description = (o["description"] as? JsonPrimitive)?.content.orEmpty(),
                    inputSchema = o["inputSchema"] as? JsonObject ?: JsonObject(emptyMap()),
                    readOnly = (ann?.get("readOnlyHint") as? JsonPrimitive)?.booleanOrNull == true,
                    destructive = (ann?.get("destructiveHint") as? JsonPrimitive)?.booleanOrNull == true,
                )
            }
            cursor = (r["nextCursor"] as? JsonPrimitive)?.content
        } while (cursor != null && tools.size < 500)
        return tools
    }

    /** Text of the tool result (content parts joined; structuredContent if there is no text). */
    suspend fun callTool(name: String, arguments: JsonObject): String {
        connect()
        val r = request("tools/call", buildJsonObject { put("name", name); put("arguments", arguments) })
        val text = (r["content"] as? JsonArray).orEmpty().mapNotNull { c ->
            val o = c as? JsonObject ?: return@mapNotNull null
            when ((o["type"] as? JsonPrimitive)?.content) {
                "text" -> (o["text"] as? JsonPrimitive)?.content
                "resource" -> ((o["resource"] as? JsonObject)?.get("text") as? JsonPrimitive)?.content
                else -> null
            }
        }.joinToString("\n").ifEmpty { r["structuredContent"]?.toString().orEmpty() }
        if ((r["isError"] as? JsonPrimitive)?.booleanOrNull == true) throw McpException(McpException.Kind.ToolError, text.ifEmpty { "The tool failed." })
        return text
    }

    private suspend fun notify(method: String) {
        post(buildJsonObject { put("jsonrpc", "2.0"); put("method", method); putJsonObject("params") { meta() } }, null)
    }

    private suspend fun request(method: String, params: JsonObject): JsonObject {
        val id = ids.incrementAndGet()
        val body = buildJsonObject {
            put("jsonrpc", "2.0"); put("id", id); put("method", method)
            put("params", JsonObject(params + ("_meta" to buildJsonObject { meta() })))
        }
        val msg = post(body, id) ?: throw McpException(McpException.Kind.Protocol, "No response to $method")
        (msg["error"] as? JsonObject)?.let { err ->
            val code = (err["code"] as? JsonPrimitive)?.content?.toIntOrNull()
            throw McpException(if (code == -32601) McpException.Kind.Protocol else McpException.Kind.ToolError, (err["message"] as? JsonPrimitive)?.content ?: "MCP error $code")
        }
        return msg["result"] as? JsonObject ?: JsonObject(emptyMap())
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.meta() = put("io.modelcontextprotocol/protocolVersion", protocolVersion)

    /** POSTs one message; returns the JSON-RPC response with [id] (null for notifications). */
    private suspend fun post(body: JsonObject, id: Long?): JsonObject? = withContext(Dispatchers.IO) {
        val b = Request.Builder().url(url)
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", protocolVersion)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
        authorization?.takeIf { it.isNotBlank() }?.let { b.header("Authorization", it) }
        sessionId?.let { b.header("Mcp-Session-Id", it) }
        val resp = try { http.newCall(b.build()).await() } catch (e: IOException) {
            throw McpException(McpException.Kind.Network, "Can't reach the MCP server: ${e.message}")
        }
        resp.use { r ->
            r.header("Mcp-Session-Id")?.let { sessionId = it }
            when {
                r.code == 401 || r.code == 403 -> throw McpException(McpException.Kind.Unauthorized, "The MCP server refused the credentials (HTTP ${r.code}).")
                r.code == 404 && sessionId != null && id != null -> { sessionId = null; initialized = false; throw McpException(McpException.Kind.Network, "MCP session expired") }
                r.code == 404 || r.code == 405 || (r.code == 400 && id != null && !initialized) -> throw McpException(McpException.Kind.Protocol, "HTTP ${r.code}")
                !r.isSuccessful -> throw McpException(McpException.Kind.Network, "MCP server error HTTP ${r.code}")
            }
            if (id == null) return@withContext null
            val text = r.body.string()
            val type = r.header("Content-Type").orEmpty()
            val messages: List<JsonElement> = if (type.startsWith("text/event-stream")) sseData(text).mapNotNull { runCatching { json.parseToJsonElement(it) }.getOrNull() }
            else listOf(json.parseToJsonElement(text))
            messages.flatMap { if (it is JsonArray) it else listOf(it) }
                .mapNotNull { it as? JsonObject }
                .firstOrNull { (it["id"] as? JsonPrimitive)?.content == id.toString() }
        }
    }

    companion object {
        const val LEGACY_VERSION = "2025-11-25"
        const val STATELESS_VERSION = "2026-07-28"

        /** `data:` payloads of an SSE stream, one per event. */
        fun sseData(stream: String): List<String> = stream.replace("\r\n", "\n").split("\n\n").mapNotNull { event ->
            event.lines().filter { it.startsWith("data:") }.joinToString("\n") { it.removePrefix("data:").removePrefix(" ") }.takeIf { it.isNotEmpty() }
        }
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) = cont.resume(response) { _, r, _ -> r.close() }
        override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
    })
    cont.invokeOnCancellation { cancel() }
}
