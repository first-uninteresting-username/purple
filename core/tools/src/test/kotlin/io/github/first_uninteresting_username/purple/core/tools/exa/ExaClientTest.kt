package io.github.first_uninteresting_username.purple.core.tools.exa

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

class ExaClientTest {
    private val server = MockWebServer()
    private lateinit var client: ExaClient
    private val usage = mutableListOf<ExaUsage>()

    @Before fun setUp() {
        server.start()
        client = ExaClient(OkHttpClient(), apiKey = { "test-key" }, baseUrl = server.url("/"), onUsage = { usage += it })
    }

    @After fun tearDown() = server.close()

    private fun json(code: Int = 200, body: String) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun recordedJson(): JsonObject {
        val r = server.takeRequest()
        assertThat(r.headers["x-api-key"]).isEqualTo("test-key")
        return Json.parseToJsonElement(r.body!!.utf8()).jsonObject
    }

    @Test fun `key check sends the candidate key with an empty search body, free`() = runTest {
        server.enqueue(json(400, """{"error":"Invalid request body","tag":"INVALID_REQUEST_BODY"}"""))
        assertThat(client.checkKey(" other-key ")).isEqualTo(ExaKeyStatus.Valid)
        val r = server.takeRequest()
        assertThat(r.url.encodedPath).isEqualTo("/search")
        assertThat(r.headers["x-api-key"]).isEqualTo("other-key")
        assertThat(r.body!!.utf8()).isEqualTo("{}")
        assertThat(usage).isEmpty()
    }

    @Test fun `key check maps status codes`() = runTest {
        mapOf(401 to ExaKeyStatus.Invalid, 403 to ExaKeyStatus.Invalid, 402 to ExaKeyStatus.OutOfCredits,
            429 to ExaKeyStatus.RateLimited, 500 to ExaKeyStatus.ServerError).forEach { (code, want) ->
            server.enqueue(json(code, "{}"))
            assertThat(client.checkKey("k")).isEqualTo(want)
        }
    }

    @Test fun `key check reports network failures`() = runTest {
        val dead = ExaClient(OkHttpClient(), apiKey = { null }, baseUrl = "http://127.0.0.1:1/".toHttpUrl())
        assertThat(dead.checkKey("k")).isEqualTo(ExaKeyStatus.Network)
    }

    @Test fun `lite search sends a minimal body and parses results and cost`() = runTest {
        server.enqueue(json(body = SEARCH_RESPONSE))
        val r = client.search(ExaSearchRequest("weather warsaw", type = ExaSearchType.Lite, numResults = 3))
        val body = recordedJson()
        assertThat(body["query"]!!.jsonPrimitive.content).isEqualTo("weather warsaw")
        assertThat(body["type"]!!.jsonPrimitive.content).isEqualTo("lite")
        assertThat(body["numResults"]!!.jsonPrimitive.content).isEqualTo("3")
        assertThat(body["contents"]!!.jsonObject["highlights"]!!.jsonPrimitive.content).isEqualTo("true")
        // lite rejects unsupported params rather than ignoring them: never send category on lite
        assertThat(body.keys).doesNotContain("category")
        assertThat(r.results).hasSize(2)
        assertThat(r.results[0].title).isEqualTo("Warsaw weather")
        assertThat(r.results[0].highlights).containsExactly("Sunny, 3°C")
        assertThat(r.results[1].publishedDate).isNull()
        assertThat(r.costDollars).isEqualTo(0.004)
        assertThat(usage).containsExactly(ExaUsage(ExaCallKind.Lite, 0.004, priced = true))
    }

    @Test fun `auto search sends filters`() = runTest {
        server.enqueue(json(body = SEARCH_RESPONSE))
        client.search(
            ExaSearchRequest(
                "android news", type = ExaSearchType.Auto, numResults = 5, category = "news",
                includeDomains = listOf("android.com"), startPublishedDate = "2026-12-01",
            ),
        )
        val body = recordedJson()
        assertThat(body["type"]!!.jsonPrimitive.content).isEqualTo("auto")
        assertThat(body["category"]!!.jsonPrimitive.content).isEqualTo("news")
        assertThat(body["includeDomains"]!!.jsonArray.map { it.jsonPrimitive.content }).containsExactly("android.com")
        assertThat(body["startPublishedDate"]!!.jsonPrimitive.content).isEqualTo("2026-12-01")
        assertThat(body.keys).doesNotContain("excludeDomains")
    }

    @Test fun `missing cost falls back to the price table`() = runTest {
        server.enqueue(json(body = """{"requestId":"r","results":[]}"""))
        val r = client.search(ExaSearchRequest("q", type = ExaSearchType.Auto))
        assertThat(r.costDollars).isEqualTo(ExaPrices.Default.auto)
        assertThat(usage.single()).isEqualTo(ExaUsage(ExaCallKind.Auto, ExaPrices.Default.auto, priced = false))
    }

    @Test fun `contents parses text and statuses`() = runTest {
        server.enqueue(json(body = CONTENTS_RESPONSE))
        val r = client.contents(listOf("https://example.com/a"), maxCharacters = 1000)
        val body = recordedJson()
        assertThat(body["urls"]!!.jsonArray.single().jsonPrimitive.content).isEqualTo("https://example.com/a")
        assertThat(body["text"]!!.jsonObject["maxCharacters"]!!.jsonPrimitive.content).isEqualTo("1000")
        assertThat(server.takeRequestCount()).isEqualTo(1)
        assertThat(r.pages.single().text).isEqualTo("Hello page")
        assertThat(r.failed).containsExactly("https://example.com/b")
        assertThat(usage.single()).isEqualTo(ExaUsage(ExaCallKind.Contents, 0.001, priced = true))
    }

    @Test fun `http errors map to typed failures`() = runTest {
        for ((code, kind) in listOf(401 to ExaFailure.InvalidKey, 402 to ExaFailure.OutOfCredits, 429 to ExaFailure.RateLimited, 500 to ExaFailure.Server)) {
            server.enqueue(json(code, """{"error":"nope"}"""))
            val e = runCatching { client.search(ExaSearchRequest("q")) }.exceptionOrNull()
            assertThat(e).isInstanceOf(ExaException::class.java)
            assertThat((e as ExaException).failure).isEqualTo(kind)
        }
        assertThat(usage).isEmpty()
    }

    @Test fun `missing key fails without a request`() = runTest {
        val c = ExaClient(OkHttpClient(), apiKey = { null }, baseUrl = server.url("/"))
        val e = runCatching { c.search(ExaSearchRequest("q")) }.exceptionOrNull() as ExaException
        assertThat(e.failure).isEqualTo(ExaFailure.NoKey)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test fun `agent run streams sources and returns the completed run`() = runTest {
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(AGENT_SSE).build(),
        )
        val sources = mutableListOf<ExaSource>()
        val r = client.agentRun("kotlin version?", onSource = { sources += it })
        val req = server.takeRequest()
        assertThat(req.headers["Accept"]).isEqualTo("text/event-stream")
        val body = Json.parseToJsonElement(req.body!!.utf8()).jsonObject
        assertThat(body["effort"]!!.jsonPrimitive.content).isEqualTo("minimal")
        assertThat(sources.map { it.url }).containsExactly("https://kotlinlang.org/docs/faq.html", "https://example.com/x")
        assertThat(r.text).isEqualTo("Kotlin is 2.5.0. Kotlin FAQ")
        assertThat(r.citations.map { it.url }).containsExactly("https://kotlinlang.org/docs/faq.html")
        assertThat(r.costDollars).isEqualTo(0.012)
        assertThat(usage.single()).isEqualTo(ExaUsage(ExaCallKind.Agent, 0.012, priced = true))
    }

    @Test fun `agent run failure event throws`() = runTest {
        server.enqueue(
            MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(
                "event: agent_run.created\ndata: {\"id\":\"a\",\"status\":\"queued\"}\n\n" +
                    "event: agent_run.failed\ndata: {\"id\":\"a\",\"status\":\"failed\",\"error\":{\"code\":\"X\",\"message\":\"broke\"}}\n\n",
            ).build(),
        )
        val e = runCatching { client.agentRun("q") }.exceptionOrNull() as ExaException
        assertThat(e.failure).isEqualTo(ExaFailure.AgentFailed)
        assertThat(e.message).contains("broke")
    }

    @Test fun `agent stream ending without completion throws`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(": keep-alive\n\n").build())
        val e = runCatching { client.agentRun("q") }.exceptionOrNull() as ExaException
        assertThat(e.failure).isEqualTo(ExaFailure.AgentFailed)
    }

    private fun MockWebServer.takeRequestCount() = requestCount

    companion object {
        val SEARCH_RESPONSE = """
            {"requestId":"r1","resolvedSearchType":"lite","searchTime":120.5,
             "results":[
               {"id":"https://a.example/w","url":"https://a.example/w","title":"Warsaw weather","publishedDate":"2026-12-09T00:00:00.000Z","highlights":["Sunny, 3°C"],"image":"https://a.example/i.png"},
               {"id":"https://b.example","url":"https://b.example","title":"B","highlights":["b1","b2"]}
             ],
             "costDollars":{"total":0.004,"search":{"neural":0.004}}}
        """.trimIndent()
        val CONTENTS_RESPONSE = """
            {"requestId":"r2","results":[{"id":"https://example.com/a","url":"https://example.com/a","title":"A","text":"Hello page"}],
             "statuses":[{"id":"https://example.com/a","status":"success","source":"cached"},{"id":"https://example.com/b","status":"error","error":{"tag":"CRAWL_NOT_FOUND","httpStatusCode":404}}],
             "costDollars":{"total":0.001,"contents":{"text":0.001}}}
        """.trimIndent()
        val AGENT_SSE = listOf(
            "id: 1\nevent: agent_run.created\ndata: {\"id\":\"agent_run_1\",\"status\":\"queued\"}\n\n",
            ": keep-alive\n\n",
            "event: agent_run.started\ndata: {\"id\":\"agent_run_1\",\"status\":\"running\"}\n\n",
            "event: agent_run.source.added\ndata: {\"callId\":\"c\",\"source\":{\"url\":\"https://kotlinlang.org/docs/faq.html\",\"title\":\"Kotlin FAQ\"}}\n\n",
            "event: agent_run.source.added\ndata: {\"callId\":\"c\",\"url\":\"https://example.com/x\",\"title\":\"X\"}\n\n",
            "event: agent_run.completed\ndata: {\"id\":\"agent_run_1\",\"status\":\"completed\",\"output\":{\"text\":\"Kotlin is **2.5.0**. [Kotlin FAQ](https://kotlinlang.org/docs/faq.html)\",\"grounding\":[{\"field\":\"text\",\"citations\":[{\"url\":\"https://kotlinlang.org/docs/faq.html\",\"title\":\"Kotlin FAQ\"}]}]},\"usage\":{\"searches\":3},\"costDollars\":{\"total\":0.012,\"search\":0.012,\"agentCompute\":0}}\n\n",
        ).joinToString("")
    }
}
