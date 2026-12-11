package io.github.first_uninteresting_username.purple.core.tools.delegate

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolCall
import io.github.first_uninteresting_username.purple.core.tools.ToolResponse
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import kotlinx.coroutines.async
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
import org.junit.Test

class DelegateToolsTest {
    private val server = MockWebServer().apply { start() }
    @After fun tearDown() = server.close()

    private fun spec(name: String) = ToolSpec(
        name, "does $name",
        ToolSchema.obj(mapOf("id" to ToolSchema.integer("Element id."))),
        ToolBehavior.Blocking, SideEffect.None, lockScreenAllowed = false,
    )

    private class Host(val endpoint: AgentEndpoint?, val specs: List<ToolSpec>) : DelegateHost {
        val calls = mutableListOf<ToolCall>()
        var stop = false
        override suspend fun endpoint() = endpoint
        override fun tools() = specs
        override suspend fun run(call: ToolCall): ToolResponse {
            calls += call
            val image = if (call.name == "look_at_screen") byteArrayOf(1, 2, 3) else null
            return ToolResponse(call.id, call.name, buildJsonObject { put("done", "tapped [${call.args["id"]}]") }, null, image)
        }
        override fun stopped() = stop
        override fun context() = "Now: Friday."
    }

    private fun host(api: AgentApi, tools: List<String> = listOf("read_screen", "tap", "look_at_screen")) =
        Host(AgentEndpoint(api, server.url("/v1").toString(), "m-1", "sk-test"), tools.map(::spec))

    private fun json(body: String) = MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(body).build()
    private fun requestJson(): JsonObject = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
    private fun args(vararg kv: Pair<String, Any>) = JsonObject(kv.associate { (k, v) -> k to if (v is List<*>) JsonArray(v.map { JsonPrimitive(it as String) }) else JsonPrimitive(v as String) })

    @Test fun `OpenAI chat completions - tool calls, screenshots as a user message, then the report`() = runTest {
        val h = host(AgentApi.OpenAiChat)
        server.enqueue(json("""{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
            {"id":"c1","type":"function","function":{"name":"tap","arguments":"{\"id\":12}"}},
            {"id":"c2","type":"function","function":{"name":"look_at_screen","arguments":"{}"}}]}}]}"""))
        server.enqueue(json("""{"choices":[{"message":{"role":"assistant","content":"Sent it to Ana."}}]}"""))
        val r = DelegateTools(h, OkHttpClient()).delegate.invoke(args("task" to "Send hi to Ana")) as ToolResult.Ok
        assertThat(r.value["status"]!!.jsonPrimitive.content).isEqualTo("done")
        assertThat(r.value["report"]!!.jsonPrimitive.content).isEqualTo("Sent it to Ana.")
        assertThat(h.calls.map { it.name }).containsExactly("tap", "look_at_screen").inOrder()

        val first = requestJson()
        assertThat(server.takeRequest().let { it.headers["Authorization"] }).isEqualTo("Bearer sk-test")
        assertThat(first["model"]!!.jsonPrimitive.content).isEqualTo("m-1")
        val fn = first["tools"]!!.jsonArray[0].jsonObject["function"]!!.jsonObject
        assertThat(fn["parameters"]!!.jsonObject["type"]!!.jsonPrimitive.content).isEqualTo("object") // Gemini OBJECT → JSON Schema
        assertThat(fn["parameters"]!!.jsonObject["properties"]!!.jsonObject["id"]!!.jsonObject["type"]!!.jsonPrimitive.content).isEqualTo("integer")
        val msgs = first["messages"]!!.jsonArray
        assertThat(msgs[0].jsonObject["content"]!!.jsonPrimitive.content).contains("Now: Friday.")
        assertThat(msgs[0].jsonObject["content"]!!.jsonPrimitive.content).contains("Phone control")
        assertThat(msgs[1].jsonObject["content"]!!.jsonPrimitive.content).isEqualTo("Send hi to Ana")
    }

    @Test fun `OpenAI chat completions - second request carries results and the image`() = runTest {
        val h = host(AgentApi.OpenAiChat)
        server.enqueue(json("""{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
            {"id":"c2","type":"function","function":{"name":"look_at_screen","arguments":"{}"}}]}}]}"""))
        server.enqueue(json("""{"choices":[{"message":{"role":"assistant","content":"ok"}}]}"""))
        DelegateTools(h, OkHttpClient()).delegate.invoke(args("task" to "look"))
        server.takeRequest()
        val second = requestJson()["messages"]!!.jsonArray
        val roles = second.map { it.jsonObject["role"]!!.jsonPrimitive.content }
        assertThat(roles).containsExactly("system", "user", "assistant", "tool", "user").inOrder()
        assertThat(second[3].jsonObject["tool_call_id"]!!.jsonPrimitive.content).isEqualTo("c2")
        val image = second[4].jsonObject["content"]!!.jsonArray[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content
        assertThat(image).isEqualTo("data:image/jpeg;base64,AQID")
    }

    @Test fun `OpenAI responses - function_call_output with the image inside`() = runTest {
        val h = host(AgentApi.OpenAiResponses)
        server.enqueue(json("""{"output":[{"type":"reasoning","id":"rs_1","summary":[]},
            {"type":"function_call","id":"fc_1","call_id":"c1","name":"look_at_screen","arguments":"{}"}]}"""))
        server.enqueue(json("""{"output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Done."}]}]}"""))
        val r = DelegateTools(h, OkHttpClient()).delegate.invoke(args("task" to "look")) as ToolResult.Ok
        assertThat(r.value["report"]!!.jsonPrimitive.content).isEqualTo("Done.")
        val first = requestJson()
        assertThat(server.url("/v1/responses").encodedPath).isEqualTo("/v1/responses")
        assertThat(first["instructions"]!!.jsonPrimitive.content).contains("helper for Purple")
        assertThat(first["tools"]!!.jsonArray[0].jsonObject["name"]!!.jsonPrimitive.content).isEqualTo("read_screen")
        val input = requestJson()["input"]!!.jsonArray
        assertThat(input.map { it.jsonObject["type"]?.jsonPrimitive?.content }).containsExactly(null, "reasoning", "function_call", "function_call_output").inOrder()
        val out = input[3].jsonObject["output"]!!.jsonArray
        assertThat(out[1].jsonObject["type"]!!.jsonPrimitive.content).isEqualTo("input_image")
        assertThat(out[1].jsonObject["image_url"]!!.jsonPrimitive.content).isEqualTo("data:image/jpeg;base64,AQID")
    }

    @Test fun `Anthropic messages - tool_use, tool_result with image, headers`() = runTest {
        val h = host(AgentApi.Anthropic)
        server.enqueue(json("""{"content":[{"type":"text","text":"Looking."},{"type":"tool_use","id":"tu1","name":"look_at_screen","input":{}}],"stop_reason":"tool_use"}"""))
        server.enqueue(json("""{"content":[{"type":"text","text":"It's the home screen."}],"stop_reason":"end_turn"}"""))
        val r = DelegateTools(h, OkHttpClient()).delegate.invoke(args("task" to "look")) as ToolResult.Ok
        assertThat(r.value["report"]!!.jsonPrimitive.content).isEqualTo("It's the home screen.")
        val req1 = server.takeRequest()
        assertThat(req1.url.encodedPath).isEqualTo("/v1/messages")
        assertThat(req1.headers["x-api-key"]).isEqualTo("sk-test")
        assertThat(req1.headers["anthropic-version"]).isEqualTo("2023-06-01")
        val first = Json.parseToJsonElement(req1.body!!.utf8()).jsonObject
        assertThat(first["tools"]!!.jsonArray[0].jsonObject["input_schema"]!!.jsonObject["type"]!!.jsonPrimitive.content).isEqualTo("object")
        val msgs = requestJson()["messages"]!!.jsonArray
        val result = msgs[2].jsonObject["content"]!!.jsonArray[0].jsonObject
        assertThat(result["type"]!!.jsonPrimitive.content).isEqualTo("tool_result")
        assertThat(result["tool_use_id"]!!.jsonPrimitive.content).isEqualTo("tu1")
        val img = result["content"]!!.jsonArray[1].jsonObject
        assertThat(img["source"]!!.jsonObject["data"]!!.jsonPrimitive.content).isEqualTo("AQID")
    }

    @Test fun `only the tools asked for, unknown names noted, other calls refused`() = runTest {
        val h = host(AgentApi.OpenAiChat)
        server.enqueue(json("""{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
            {"id":"c1","type":"function","function":{"name":"tap","arguments":"{}"}}]}}]}"""))
        server.enqueue(json("""{"choices":[{"message":{"role":"assistant","content":"Couldn't tap."}}]}"""))
        val r = DelegateTools(h, OkHttpClient()).delegate.invoke(args("task" to "x", "tools" to listOf("read_screen", "fly"))) as ToolResult.Ok
        assertThat(h.calls).isEmpty()
        assertThat(r.value["note"]!!.jsonPrimitive.content).contains("fly")
        val first = requestJson()
        assertThat(first["tools"]!!.jsonArray.map { it.jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content }).containsExactly("read_screen")
        assertThat(first["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content).contains("Phone control")
    }

    @Test fun `stop, step limit, API errors and no endpoint`() = runTest {
        val noEndpoint = DelegateTools(Host(null, emptyList()), OkHttpClient()).delegate.invoke(args("task" to "x")) as ToolResult.Error
        assertThat(noEndpoint.message).contains("Settings")

        val h = host(AgentApi.OpenAiChat)
        h.stop = true
        assertThat((DelegateTools(h, OkHttpClient()).delegate.invoke(args("task" to "x")) as ToolResult.Error).message).contains("Stop")

        val loop = host(AgentApi.OpenAiChat)
        repeat(3) {
            server.enqueue(json("""{"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
                {"id":"c$it","type":"function","function":{"name":"read_screen","arguments":"{}"}}]}}]}"""))
        }
        val limited = DelegateTools(loop, OkHttpClient(), maxSteps = 2).delegate.invoke(args("task" to "x")) as ToolResult.Error
        assertThat(limited.message).contains("2 steps")

        server.enqueue(MockResponse.Builder().code(401).body("""{"error":{"message":"bad key"}}""").build())
        val failed = DelegateTools(host(AgentApi.OpenAiChat), OkHttpClient()).delegate.invoke(args("task" to "x")) as ToolResult.Error
        assertThat(failed.message).contains("401: bad key")
    }

    @Test fun `delegate_task is non-blocking and needs a task`() = runTest {
        val t = DelegateTools(host(AgentApi.Anthropic), OkHttpClient()).delegate
        assertThat(t.spec.behavior).isEqualTo(ToolBehavior.NonBlocking)
        assertThat((t.invoke(JsonObject(emptyMap())) as ToolResult.Error).message).contains("task")
    }

    /** A host whose tool calls wait at [gate] (the helper is mid-task). */
    private class SlowHost(endpoint: AgentEndpoint) : DelegateHost {
        val ep = endpoint
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        override suspend fun endpoint() = ep
        override fun tools() = listOf("read_screen", "tap").map { n ->
            ToolSpec(n, n, ToolSchema.obj(emptyMap()), ToolBehavior.Blocking, SideEffect.None, lockScreenAllowed = false)
        }
        override suspend fun run(call: ToolCall): ToolResponse {
            // Calls made by the helper carry the HelperCall marker (they may use the held phone).
            check(kotlin.coroutines.coroutineContext[io.github.first_uninteresting_username.purple.core.tools.agent.HelperCall] != null)
            entered.complete(Unit)
            gate.await()
            return ToolResponse(call.id, call.name, buildJsonObject { put("done", "tapped") }, null)
        }
    }

    @Test fun `check_task shows progress, cancel_task stops it, one task at a time, the phone is held meanwhile`() = kotlinx.coroutines.runBlocking {
        val lock = io.github.first_uninteresting_username.purple.core.tools.agent.PhoneLock()
        val h = SlowHost(AgentEndpoint(AgentApi.Anthropic, server.url("/v1").toString(), "m", ""))
        val tools = DelegateTools(h, OkHttpClient(), lock)
        assertThat((tools.checkTask.invoke(JsonObject(emptyMap())) as ToolResult.Ok).value["status"]!!.jsonPrimitive.content).isEqualTo("no task")
        server.enqueue(json("""{"content":[{"type":"text","text":"Opening Settings."},{"type":"tool_use","id":"t1","name":"tap","input":{}}]}"""))
        val result = async { tools.delegate.invoke(args("task" to "turn on dark theme")) }
        h.entered.await()
        val check = (tools.checkTask.invoke(JsonObject(emptyMap())) as ToolResult.Ok).value
        assertThat(check["status"]!!.jsonPrimitive.content).isEqualTo("running")
        assertThat(check["helper_said"]!!.jsonPrimitive.content).isEqualTo("Opening Settings.")
        assertThat(lock.heldFor).isEqualTo("turn on dark theme")
        assertThat(lock.refusal()).contains("check_task")
        assertThat((tools.delegate.invoke(args("task" to "another")) as ToolResult.Error).message).contains("still working")
        tools.cancelTask.invoke(JsonObject(emptyMap())) as ToolResult.Ok
        val r = result.await() as ToolResult.Ok
        assertThat(r.value["status"]!!.jsonPrimitive.content).isEqualTo("cancelled")
        assertThat(r.value["report"]!!.jsonPrimitive.content).isEqualTo("Opening Settings.")
        assertThat(lock.heldFor).isNull()
        assertThat((tools.checkTask.invoke(JsonObject(emptyMap())) as ToolResult.Ok).value["status"]!!.jsonPrimitive.content).isEqualTo("cancelled")
        assertThat((tools.cancelTask.invoke(JsonObject(emptyMap())) as ToolResult.Error).message).contains("No task")
    }

    @Test fun `a task without phone tools doesn't hold the phone`() = runTest {
        val lock = io.github.first_uninteresting_username.purple.core.tools.agent.PhoneLock()
        val h = host(AgentApi.OpenAiChat, tools = listOf("search"))
        server.enqueue(json("""{"choices":[{"message":{"role":"assistant","content":"Found it."}}]}"""))
        DelegateTools(h, OkHttpClient(), lock).delegate.invoke(args("task" to "look it up"))
        assertThat(lock.heldFor).isNull()
        assertThat(requestJson()["messages"]!!.jsonArray[0].jsonObject["content"]!!.jsonPrimitive.content).doesNotContain("Phone control")
    }

    @Test fun `endpoint urls default per API`() {
        assertThat(AgentEndpoint(AgentApi.Anthropic, "", "m", "").url).isEqualTo("https://api.anthropic.com/v1/messages")
        assertThat(AgentEndpoint(AgentApi.OpenAiResponses, "http://pc:1234/v1/", "m", "").url).isEqualTo("http://pc:1234/v1/responses")
        assertThat(AgentEndpoint(AgentApi.OpenAiChat, " ", "m", "").url).isEqualTo("https://api.openai.com/v1/chat/completions")
    }
}
