package io.github.first_uninteresting_username.purple.core.tools.delegate

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolCall
import io.github.first_uninteresting_username.purple.core.tools.ToolResponse
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test

class TextChatTest {
    private val server = MockWebServer().apply { start() }
    @After fun tearDown() = server.close()

    private val search = ToolSpec(
        "quick_search", "searches", ToolSchema.obj(mapOf("q" to ToolSchema.string("Query."))),
        ToolBehavior.Blocking, SideEffect.None, lockScreenAllowed = true,
    )
    private val calls = mutableListOf<ToolCall>()
    private val usages = mutableListOf<AgentUsage>()

    private fun chat(api: AgentApi, prior: List<ChatTurn> = emptyList(), baseUrl: String = server.url("/v1").toString()) = TextChat(
        AgentEndpoint(api, baseUrl, "m-1", "sk-test"), OkHttpClient(), "You are Purple.", listOf(search), prior,
        run = { c -> calls += c; ToolResponse(c.id, c.name, buildJsonObject { put("hits", 2) }, null) },
        cacheKey = "purple-chat-1",
        onUsage = { usages += it },
    )

    private fun json(body: String) = MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(body).build()
    private fun request(): JsonObject = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
    private fun JsonObject.cache(): String? = (this["cache_control"] as? JsonObject)?.get("type")?.jsonPrimitive?.content

    @Test fun `Anthropic - system and newest message carry cache breakpoints, the history doesn't`() = runTest {
        val c = chat(AgentApi.Anthropic, prior = listOf(ChatTurn(true, "Hi"), ChatTurn(false, "Hello!")))
        server.enqueue(json("""{"content":[{"type":"tool_use","id":"tu1","name":"quick_search","input":{"q":"x"}}],"usage":{"input_tokens":20,"cache_creation_input_tokens":900,"cache_read_input_tokens":0,"output_tokens":10}}"""))
        server.enqueue(json("""{"content":[{"type":"text","text":"Two hits."}],"usage":{"input_tokens":30,"cache_creation_input_tokens":40,"cache_read_input_tokens":900,"output_tokens":5}}"""))
        assertThat(c.send("Search x")).isEqualTo("Two hits.")
        server.enqueue(json("""{"content":[{"type":"text","text":"Sure."}]}"""))
        assertThat(c.send("Thanks")).isEqualTo("Sure.")

        val first = request()
        val system = first["system"]!!.jsonArray.single().jsonObject
        assertThat(system["text"]!!.jsonPrimitive.content).isEqualTo("You are Purple.")
        assertThat(system.cache()).isEqualTo("ephemeral")
        val m1 = first["messages"]!!.jsonArray.map { it.jsonObject }
        assertThat(m1.map { it["role"]!!.jsonPrimitive.content }).containsExactly("user", "assistant", "user").inOrder()
        assertThat(m1[0]["content"]!!.jsonPrimitive.content).isEqualTo("Hi") // untouched: no breakpoint
        assertThat(m1[2]["content"]!!.jsonArray.single().jsonObject.cache()).isEqualTo("ephemeral")

        val second = request()["messages"]!!.jsonArray.map { it.jsonObject }
        assertThat(second).hasSize(5)
        // The earlier newest message lost its breakpoint; the tool result has it now.
        assertThat(second[2]["content"]!!.jsonPrimitive.content).isEqualTo("Search x")
        assertThat(second[4]["content"]!!.jsonArray.single().jsonObject["type"]!!.jsonPrimitive.content).isEqualTo("tool_result")
        assertThat(second[4]["content"]!!.jsonArray.single().jsonObject.cache()).isEqualTo("ephemeral")

        val third = request()["messages"]!!.jsonArray.map { it.jsonObject }
        assertThat(third.subList(0, 5).map { it.toString() }.drop(0).take(4)).isEqualTo(second.subList(0, 4).map { it.toString() })
        assertThat(third.map { it["role"]!!.jsonPrimitive.content }).containsExactly("user", "assistant", "user", "assistant", "user", "assistant", "user").inOrder()

        assertThat(calls.single().args["q"]!!.jsonPrimitive.content).isEqualTo("x")
        assertThat(usages[1]).isEqualTo(AgentUsage(input = 970, cachedInput = 900, cacheWrite = 40, output = 5))
    }

    @Test fun `OpenAI chat - cache key only to OpenAI's own API, cached tokens read from usage`() = runTest {
        val c = chat(AgentApi.OpenAiChat)
        server.enqueue(json("""{"choices":[{"message":{"role":"assistant","content":"Hi."}}],"usage":{"prompt_tokens":1500,"prompt_tokens_details":{"cached_tokens":1280},"completion_tokens":3}}"""))
        c.send("Hello")
        val body = request()
        assertThat(body.containsKey("prompt_cache_key")).isFalse()
        assertThat(body["messages"]!!.jsonArray.map { it.jsonObject["role"]!!.jsonPrimitive.content }).containsExactly("system", "user").inOrder()
        assertThat(usages.single()).isEqualTo(AgentUsage(1500, 1280, 0, 3))
    }

    @Test fun `only OpenAI's own API gets the cache key`() {
        assertThat(AgentEndpoint(AgentApi.OpenAiResponses, "", "m", "k").acceptsCacheKey).isTrue()
        assertThat(AgentEndpoint(AgentApi.OpenAiChat, "https://api.openai.com/v1/", "m", "k").acceptsCacheKey).isTrue()
        assertThat(AgentEndpoint(AgentApi.OpenAiChat, "https://openrouter.ai/api/v1", "m", "k").acceptsCacheKey).isFalse()
        assertThat(AgentEndpoint(AgentApi.Anthropic, "", "m", "k").acceptsCacheKey).isFalse()
    }

    @Test fun `seed turns merge so roles alternate, and a model-first transcript gets a user line first`() = runTest {
        val c = chat(AgentApi.Anthropic, prior = listOf(ChatTurn(false, "Welcome."), ChatTurn(true, "a"), ChatTurn(true, "b")))
        server.enqueue(json("""{"content":[{"type":"text","text":"ok"}]}"""))
        c.send("c")
        val msgs = request()["messages"]!!.jsonArray.map { it.jsonObject }
        assertThat(msgs.map { it["role"]!!.jsonPrimitive.content }).containsExactly("user", "assistant", "user").inOrder()
        assertThat(msgs[1]["content"]!!.jsonPrimitive.content).isEqualTo("Welcome.")
        assertThat(msgs[2]["content"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content).isEqualTo("a\n\nb\n\nc")
    }

    @Test fun `a failed turn leaves no tool call without a result, and the next message still works`() = runTest {
        val c = chat(AgentApi.OpenAiResponses)
        server.enqueue(json("""{"output":[{"type":"function_call","id":"fc","call_id":"c1","name":"quick_search","arguments":"{}"}]}"""))
        server.enqueue(MockResponse.Builder().code(500).body("""{"error":{"message":"overloaded"}}""").build())
        assertThrows(AgentApiException::class.java) { kotlinx.coroutines.runBlocking { c.send("one") } }
        server.enqueue(json("""{"output":[{"type":"message","content":[{"type":"output_text","text":"two"}]}]}"""))
        assertThat(c.send("again")).isEqualTo("two")
        repeat(2) { server.takeRequest() }
        val input = request()["input"]!!.jsonArray.map { it.jsonObject }
        assertThat(input.map { it["role"]?.jsonPrimitive?.content ?: it["type"]!!.jsonPrimitive.content })
            .containsExactly("user", "assistant", "user").inOrder()
        assertThat(input[1]["content"]!!.jsonPrimitive.content).contains("overloaded")
    }

    @Test fun `unknown tools are refused, not run`() = runTest {
        val c = chat(AgentApi.OpenAiChat)
        server.enqueue(json("""{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[{"id":"c1","type":"function","function":{"name":"rm_rf","arguments":"{}"}}]}}]}"""))
        server.enqueue(json("""{"choices":[{"message":{"role":"assistant","content":"Can't."}}]}"""))
        assertThat(c.send("do it")).isEqualTo("Can't.")
        assertThat(calls).isEmpty()
        server.takeRequest()
        val tool = request()["messages"]!!.jsonArray.last().jsonObject
        assertThat(tool["content"]!!.jsonPrimitive.content).contains("No tool 'rm_rf'")
    }
}
