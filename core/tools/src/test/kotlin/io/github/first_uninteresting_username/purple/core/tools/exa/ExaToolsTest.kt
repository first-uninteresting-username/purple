package io.github.first_uninteresting_username.purple.core.tools.exa

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolPresentation
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

class ExaToolsTest {
    private val server = MockWebServer()
    private lateinit var tools: ExaTools
    private val sources = mutableListOf<List<ExaSource>>()

    @Before fun setUp() {
        server.start()
        val client = ExaClient(OkHttpClient(), apiKey = { "k" }, baseUrl = server.url("/"))
        tools = ExaTools(client, onSources = { sources += it })
    }

    @After fun tearDown() = server.close()

    private fun ok(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
    private fun sentBody(): JsonObject = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject

    @Test fun `specs follow the plan`() {
        val byName = tools.all.associateBy { it.spec.name }
        assertThat(byName.keys).containsExactly("quick_search", "search", "read_url", "research")
        for (t in tools.all) {
            assertThat(t.spec.sideEffect).isEqualTo(SideEffect.None)
            assertThat(t.spec.lockScreenAllowed).isTrue()
            assertThat(t.spec.presentation).isEqualTo(ToolPresentation.Search)
            assertThat(t.spec.behavior).isEqualTo(ToolBehavior.NonBlocking)
            assertThat(t.spec.scheduling).isEqualTo(ResultScheduling.WhenIdle)
        }
    }

    @Test fun `quick_search uses lite and returns compact results and source cards`() = runTest {
        server.enqueue(ok(ExaClientTest.SEARCH_RESPONSE))
        val r = tools.quickSearch.invoke(buildJsonObject { put("query", "weather warsaw") }) as ToolResult.Ok
        assertThat(sentBody()["type"]!!.jsonPrimitive.content).isEqualTo("lite")
        val results = r.value["results"]!!.jsonArray
        assertThat(results).hasSize(2)
        val first = results[0].jsonObject
        assertThat(first["title"]!!.jsonPrimitive.content).isEqualTo("Warsaw weather")
        assertThat(first["url"]!!.jsonPrimitive.content).isEqualTo("https://a.example/w")
        assertThat(first["published"]!!.jsonPrimitive.content).isEqualTo("2026-12-09")
        assertThat(first["text"]!!.jsonPrimitive.content).isEqualTo("Sunny, 3°C")
        assertThat(sources.single().map { it.title }).containsExactly("Warsaw weather", "B")
    }

    @Test fun `missing query is an error`() = runTest {
        val r = tools.quickSearch.invoke(JsonObject(emptyMap()))
        assertThat(r).isInstanceOf(ToolResult.Error::class.java)
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test fun `search passes filters to auto`() = runTest {
        server.enqueue(ok(ExaClientTest.SEARCH_RESPONSE))
        tools.search.invoke(buildJsonObject {
            put("query", "pixel news"); put("category", "news"); put("since", "2026-12-01")
            putJsonArray("domains") { add(kotlinx.serialization.json.JsonPrimitive("theverge.com")) }
        })
        val b = sentBody()
        assertThat(b["type"]!!.jsonPrimitive.content).isEqualTo("auto")
        assertThat(b["category"]!!.jsonPrimitive.content).isEqualTo("news")
        assertThat(b["startPublishedDate"]!!.jsonPrimitive.content).isEqualTo("2026-12-01")
        assertThat(b["includeDomains"]!!.jsonArray.single().jsonPrimitive.content).isEqualTo("theverge.com")
    }

    @Test fun `read_url returns trimmed page text`() = runTest {
        server.enqueue(ok(ExaClientTest.CONTENTS_RESPONSE))
        val r = tools.readUrl.invoke(buildJsonObject { put("url", "https://example.com/a") }) as ToolResult.Ok
        assertThat(r.value["text"]!!.jsonPrimitive.content).isEqualTo("Hello page")
        assertThat(r.value["title"]!!.jsonPrimitive.content).isEqualTo("A")
    }

    @Test fun `read_url adds https to bare spoken domains and rejects junk`() = runTest {
        server.enqueue(ok(ExaClientTest.CONTENTS_RESPONSE))
        tools.readUrl.invoke(buildJsonObject { put("url", "example.com/a") })
        assertThat(sentBody()["urls"]!!.jsonArray.single().jsonPrimitive.content).isEqualTo("https://example.com/a")
        assertThat(tools.readUrl.invoke(buildJsonObject { put("url", "not a url") })).isInstanceOf(ToolResult.Error::class.java)
        assertThat(tools.readUrl.invoke(buildJsonObject { put("url", "file:///etc/passwd") })).isInstanceOf(ToolResult.Error::class.java)
    }

    @Test fun `read_url failure status is an error`() = runTest {
        server.enqueue(ok("""{"results":[],"statuses":[{"id":"https://x.example","status":"error"}],"costDollars":{"total":0.0}}"""))
        assertThat(tools.readUrl.invoke(buildJsonObject { put("url", "https://x.example") })).isInstanceOf(ToolResult.Error::class.java)
    }

    @Test fun `research returns plain text answer with citations`() = runTest {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/event-stream").body(ExaClientTest.AGENT_SSE).build())
        val r = tools.research.invoke(buildJsonObject { put("question", "kotlin version?") }) as ToolResult.Ok
        assertThat(r.value["answer"]!!.jsonPrimitive.content).isEqualTo("Kotlin is 2.5.0. Kotlin FAQ")
        assertThat(r.value["sources"]!!.jsonArray.single().jsonObject["url"]!!.jsonPrimitive.content)
            .isEqualTo("https://kotlinlang.org/docs/faq.html")
        // live source cards as they stream in
        assertThat(sources.flatten().map { it.url }).contains("https://example.com/x")
    }

    @Test fun `exa failures become friendly tool errors`() = runTest {
        server.enqueue(MockResponse.Builder().code(402).body("{}").build())
        val r = tools.quickSearch.invoke(buildJsonObject { put("query", "x") }) as ToolResult.Error
        assertThat(r.message).contains("out of credits")
    }

    @Test fun `markdown is stripped for speech`() {
        assertThat(stripMarkdown("**Bold** and _it_ and [link](http://x) and `code`\n# Head\n- item"))
            .isEqualTo("Bold and it and link and code\nHead\nitem")
    }
}
