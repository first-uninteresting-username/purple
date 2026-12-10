package io.github.first_uninteresting_username.purple.core.tools.mcp

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class McpToolsTest {
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private val tools = listOf(
        McpTool("get-issue", "Read an issue", obj("""{"type":"object","properties":{"n":{"type":"integer","description":"number"}},"required":["n","ghost"],"additionalProperties":false,"${'$'}schema":"x"}"""), readOnly = true, destructive = false),
        McpTool("create_issue", "", obj("""{"type":"object","properties":{"labels":{"type":"array","items":{"type":["string","null"]}},"state":{"enum":["open","closed"],"type":"string"}}}"""), readOnly = false, destructive = false),
        McpTool("delete_repo", "Delete", obj("""{"type":"object"}"""), readOnly = false, destructive = true),
    )

    @Test fun `names, side effects and allowlist`() {
        val built = McpTools.build(McpServerConfig("1", "GitHub Work", "https://x", allowedTools = setOf("get-issue", "delete_repo")), tools) { _, _ -> "" }
        assertThat(built.map { it.spec.name }).containsExactly("mcp_github_work_get_issue", "mcp_github_work_delete_repo")
        assertThat(built.map { it.spec.sideEffect }).containsExactly(SideEffect.None, SideEffect.Deletes)
        assertThat(built.all { !it.spec.lockScreenAllowed }).isTrue()
        val all = McpTools.build(McpServerConfig("1", "gh", "https://x"), tools) { _, _ -> "" }
        assertThat(all.first { it.spec.name.endsWith("create_issue") }.spec.sideEffect.needsConfirmation).isTrue()
        assertThat(McpTools.toolName("x".repeat(40), "y".repeat(80)).length).isEqualTo(64)
    }

    @Test fun `schema reduced to the Gemini subset`() {
        assertThat(McpTools.schema(tools[0].inputSchema).toString())
            .isEqualTo("""{"type":"OBJECT","properties":{"n":{"type":"INTEGER","description":"number"}},"required":["n"]}""")
        assertThat(McpTools.schema(tools[1].inputSchema).toString())
            .isEqualTo("""{"type":"OBJECT","properties":{"labels":{"type":"ARRAY","items":{"type":"STRING"}},"state":{"type":"STRING","enum":["open","closed"]}}}""")
    }

    @Test fun `calls go to the server tool name and errors are spoken`() = runTest {
        val calls = mutableListOf<String>()
        val built = McpTools.build(McpServerConfig("1", "gh", "https://x"), tools) { name, args -> calls += "$name:$args"; "ok" }
        val r = built[0].invoke(obj("""{"n":7}""")) as ToolResult.Ok
        assertThat(r.value["result"]!!.jsonPrimitive.content).isEqualTo("ok")
        assertThat(calls).containsExactly("""get-issue:{"n":7}""")
        val failing = McpTools.build(McpServerConfig("1", "gh", "https://x"), tools) { _, _ -> throw McpException(McpException.Kind.Network, "x") }
        assertThat((failing[0].invoke(JsonObject(emptyMap())) as ToolResult.Error).message).contains("Can't reach gh")
    }
}
