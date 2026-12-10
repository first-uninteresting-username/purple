package io.github.first_uninteresting_username.purple.mcp

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyStore
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.mcp.McpClient
import io.github.first_uninteresting_username.purple.core.tools.mcp.McpServerConfig
import io.github.first_uninteresting_username.purple.core.tools.mcp.McpTool
import io.github.first_uninteresting_username.purple.core.tools.mcp.McpTools
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/** MCP servers in settings (JSON in the settings DataStore); auth headers in the encrypted key store. */
class McpServers(
    private val store: DataStore<Preferences>,
    private val keys: ApiKeyStore,
    private val http: OkHttpClient,
) {
    private val key = stringPreferencesKey("mcp_servers")

    val servers: Flow<List<McpServerConfig>> = store.data.map { p -> p[key]?.let(::decode).orEmpty() }

    suspend fun add(name: String, url: String, authorization: String?): McpServerConfig {
        val s = McpServerConfig(UUID.randomUUID().toString(), name.trim(), url.trim())
        update { it + s }
        authorization?.takeIf { it.isNotBlank() }?.let { keys.setNamed(secret(s.id), normalizeAuth(it)) }
        return s
    }

    suspend fun remove(id: String) {
        update { list -> list.filter { it.id != id } }
        keys.clearNamed(secret(id))
    }

    suspend fun setEnabled(id: String, enabled: Boolean) = update { list -> list.map { if (it.id == id) it.copy(enabled = enabled) else it } }

    /** Allow or forbid one tool; the first change turns "all tools" into an explicit allowlist. */
    suspend fun setToolAllowed(id: String, tool: String, allowed: Boolean, all: List<String>) = update { list ->
        list.map { s ->
            if (s.id != id) s else {
                val current = s.allowedTools ?: all.toSet()
                s.copy(allowedTools = if (allowed) current + tool else current - tool)
            }
        }
    }

    fun client(s: McpServerConfig, authorization: String?) = McpClient(http, s.url, authorization)

    suspend fun listTools(s: McpServerConfig): List<McpTool> = client(s, keys.getNamed(secret(s.id))).listTools()

    /** Tools of every enabled server (each with a timeout; a failing server is skipped). */
    suspend fun tools(): List<Tool> = coroutineScope {
        servers.first().filter { it.enabled }.map { s ->
            async {
                val client = client(s, keys.getNamed(secret(s.id)))
                val listed = withTimeoutOrNull(5.seconds) { runCatching { client.listTools() }.getOrNull() }.orEmpty()
                McpTools.build(s, listed) { name, args -> client.callTool(name, args) }
            }
        }.awaitAll().flatten()
    }

    private suspend fun update(transform: (List<McpServerConfig>) -> List<McpServerConfig>) {
        store.edit { p -> p[key] = encode(transform(p[key]?.let(::decode).orEmpty())) }
    }

    companion object {
        private fun secret(id: String) = "mcp_auth_$id"

        /** A bare token becomes "Bearer <token>"; a full header value is kept. */
        fun normalizeAuth(v: String): String = v.trim().let { if (it.contains(' ')) it else "Bearer $it" }

        fun encode(list: List<McpServerConfig>): String = buildJsonArray {
            list.forEach { s ->
                add(buildJsonObject {
                    put("id", s.id); put("name", s.name); put("url", s.url); put("enabled", s.enabled)
                    put("allowedTools", s.allowedTools?.let { a -> JsonArray(a.sorted().map(::JsonPrimitive)) } ?: JsonNull)
                })
            }
        }.toString()

        fun decode(text: String): List<McpServerConfig> = runCatching {
            Json.parseToJsonElement(text).jsonArray.map { e ->
                val o = e.jsonObject
                McpServerConfig(
                    id = (o["id"] as JsonPrimitive).content,
                    name = (o["name"] as JsonPrimitive).content,
                    url = (o["url"] as JsonPrimitive).content,
                    allowedTools = (o["allowedTools"] as? JsonArray)?.map { (it as JsonPrimitive).content }?.toSet(),
                    enabled = (o["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true,
                )
            }
        }.getOrDefault(emptyList())
    }
}
