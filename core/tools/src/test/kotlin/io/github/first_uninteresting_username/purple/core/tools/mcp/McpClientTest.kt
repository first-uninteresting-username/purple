package io.github.first_uninteresting_username.purple.core.tools.mcp

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

class McpClientTest {
    private val server = MockWebServer()
    private lateinit var client: McpClient

    @Before fun setUp() { server.start(); client = McpClient(OkHttpClient(), server.url("/mcp").toString(), "Bearer T") }
    @After fun tearDown() = server.close()

    private fun json(body: String, session: String? = null) = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .apply { session?.let { addHeader("Mcp-Session-Id", it) } }.body(body).build()

    private fun sse(body: String) = MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(body).build()

    @Test fun `initialize, list with pagination over SSE, call - headers and session id`() = runTest {
        server.enqueue(json("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{}}}}""", session = "S1"))
        server.enqueue(MockResponse.Builder().code(202).build())
        server.enqueue(sse("event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"tools\":[{\"name\":\"get_issue\",\"description\":\"Read an issue\",\"inputSchema\":{\"type\":\"object\"},\"annotations\":{\"readOnlyHint\":true}}],\"nextCursor\":\"c2\"}}\n\n"))
        server.enqueue(json("""{"jsonrpc":"2.0","id":3,"result":{"tools":[{"name":"create_issue","inputSchema":{"type":"object"},"annotations":{"destructiveHint":false}}]}}"""))
        server.enqueue(json("""{"jsonrpc":"2.0","id":4,"result":{"content":[{"type":"text","text":"Issue #7: broken login"}]}}"""))

        val tools = client.listTools()
        assertThat(tools.map { it.name to it.readOnly }).containsExactly("get_issue" to true, "create_issue" to false).inOrder()
        assertThat(client.callTool("get_issue", JsonObject(mapOf("n" to JsonPrimitive(7))))).isEqualTo("Issue #7: broken login")

        val init = server.takeRequest()
        assertThat(init.headers["Authorization"]).isEqualTo("Bearer T")
        assertThat(init.headers["Accept"]).isEqualTo("application/json, text/event-stream")
        assertThat(init.headers["MCP-Protocol-Version"]).isEqualTo("2025-11-25")
        assertThat(init.headers["Mcp-Session-Id"]).isNull()
        val initialized = server.takeRequest()
        assertThat(Json.parseToJsonElement(initialized.body!!.utf8()).jsonObject["method"]!!.jsonPrimitive.content).isEqualTo("notifications/initialized")
        assertThat(initialized.headers["Mcp-Session-Id"]).isEqualTo("S1")
        server.takeRequest()
        val page2 = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
        assertThat(page2["params"]!!.jsonObject["cursor"]!!.jsonPrimitive.content).isEqualTo("c2")
        assertThat(page2["params"]!!.jsonObject["_meta"].toString()).contains("2025-11-25")
    }

    @Test fun `stateless server without initialize`() = runTest {
        server.enqueue(MockResponse.Builder().code(404).addHeader("Content-Type", "application/json").body("""{"jsonrpc":"2.0","id":1,"error":{"code":-32601,"message":"Method not found"}}""").build())
        server.enqueue(json("""{"jsonrpc":"2.0","id":2,"result":{"tools":[]}}"""))
        assertThat(client.listTools()).isEmpty()
        assertThat(client.protocolVersion).isEqualTo(McpClient.STATELESS_VERSION)
        server.takeRequest()
        assertThat(server.takeRequest().headers["MCP-Protocol-Version"]).isEqualTo("2026-07-28")
    }

    @Test fun `tool errors and auth failures`() = runTest {
        server.enqueue(MockResponse.Builder().code(401).build())
        assertThat((runCatching { client.listTools() }.exceptionOrNull() as McpException).kind).isEqualTo(McpException.Kind.Unauthorized)
    }

    @Test fun `isError results throw with the text`() = runTest {
        server.enqueue(json("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-11-25"}}"""))
        server.enqueue(MockResponse.Builder().code(202).build())
        server.enqueue(json("""{"jsonrpc":"2.0","id":2,"result":{"isError":true,"content":[{"type":"text","text":"repo not found"}]}}"""))
        val e = runCatching { client.callTool("x", JsonObject(emptyMap())) }.exceptionOrNull() as McpException
        assertThat(e.kind).isEqualTo(McpException.Kind.ToolError)
        assertThat(e.message).isEqualTo("repo not found")
    }

    @Test fun `sse parsing`() {
        assertThat(McpClient.sseData("id: 1\ndata: {\"a\":1}\n\n: comment\n\ndata: x\ndata: y\n\n")).containsExactly("{\"a\":1}", "x\ny").inOrder()
    }
}
