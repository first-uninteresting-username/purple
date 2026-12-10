package io.github.first_uninteresting_username.purple.core.tools.mcp

import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A configured MCP server (settings; the auth header lives in the encrypted key store). */
data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    /** Tool names the model may use; null = every tool the server offers. */
    val allowedTools: Set<String>? = null,
    val enabled: Boolean = true,
)

/**
 * MCP tools as Live function tools (PLAN.md "MCP": list tools → FunctionDeclarations, toolCall →
 * `tools/call`). Names become `mcp_<server>_<tool>`; JSON Schema is reduced to Gemini's OpenAPI
 * subset. Defaults: tools annotated read-only are silent reads, destructive ones count as deletes,
 * everything else as "sends" (asks first). MCP is personal: unlocked phone only.
 */
object McpTools {
    fun build(server: McpServerConfig, tools: List<McpTool>, call: suspend (String, JsonObject) -> String): List<Tool> =
        tools.filter { server.allowedTools == null || it.name in server.allowedTools }.map { t ->
            val spec = ToolSpec(
                name = toolName(server.name, t.name),
                description = "[${server.name}] " + t.description.ifBlank { t.name }.take(1000),
                parameters = schema(t.inputSchema),
                behavior = ToolBehavior.NonBlocking,
                sideEffect = when {
                    t.readOnly -> SideEffect.None
                    t.destructive -> SideEffect.Deletes
                    else -> SideEffect.Sends
                },
                lockScreenAllowed = false,
                scheduling = ResultScheduling.WhenIdle,
                confirmSummary = { a -> "Run “${t.name}” on ${server.name}" + (if (a.isEmpty()) "" else " with ${a.toString().take(160)}") + "?" },
            )
            object : Tool {
                override val spec = spec
                override suspend fun invoke(args: JsonObject): ToolResult = try {
                    ToolResult.Ok(buildJsonObject { put("result", call(t.name, args).take(MAX_RESULT_CHARS)) })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: McpException) {
                    ToolResult.Error(
                        when (e.kind) {
                            McpException.Kind.Unauthorized -> "${server.name} refused Purple's credentials; the user can fix the auth header in Purple's settings."
                            McpException.Kind.Network -> "Can't reach ${server.name} right now."
                            else -> "${server.name}: ${e.message}"
                        },
                    )
                }
            }
        }

    const val MAX_RESULT_CHARS = 8000

    /** `mcp_<server>_<tool>`, only [a-zA-Z0-9_], ≤64 chars (Gemini function name rules). */
    fun toolName(server: String, tool: String): String {
        fun clean(s: String) = s.replace(Regex("[^A-Za-z0-9_]+"), "_").trim('_')
        return "mcp_${clean(server).lowercase().take(16)}_${clean(tool)}".take(64)
    }

    /** JSON Schema → Gemini schema: upper-case types, keep description/enum/properties/required/items; drop the rest. */
    fun schema(s: JsonObject): JsonObject {
        val type = when (val t = s["type"]) {
            is JsonPrimitive -> t.content
            is JsonArray -> t.mapNotNull { (it as? JsonPrimitive)?.content }.firstOrNull { it != "null" }
            else -> if (s["properties"] != null) "object" else ((s["anyOf"] ?: s["oneOf"]) as? JsonArray)?.firstNotNullOfOrNull { ((it as? JsonObject)?.get("type") as? JsonPrimitive)?.content }
        } ?: "string"
        return buildJsonObject {
            put("type", type.uppercase())
            (s["description"] as? JsonPrimitive)?.let { put("description", it) }
            (s["enum"] as? JsonArray)?.let { e -> put("enum", JsonArray(e.map { JsonPrimitive((it as? JsonPrimitive)?.content ?: it.toString()) })) }
            if (type == "object") {
                val props = (s["properties"] as? JsonObject).orEmpty()
                put("properties", JsonObject(props.mapValues { (_, v) -> schema(v as? JsonObject ?: JsonObject(emptyMap())) }))
                (s["required"] as? JsonArray)?.filter { (it as? JsonPrimitive)?.content in props }?.let { put("required", JsonArray(it)) }
            }
            if (type == "array") put("items", schema(s["items"] as? JsonObject ?: JsonObject(mapOf("type" to JsonPrimitive("string")))))
        }
    }

    private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()
}
