package io.github.first_uninteresting_username.purple.core.live.catalog

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class GeminiCatalogTest {
    private val server = MockWebServer()
    private lateinit var catalog: GeminiCatalog

    @Before fun setUp() {
        server.start()
        catalog = GeminiCatalog(OkHttpClient(), baseUrl = server.url("/"))
    }

    @After fun tearDown() = server.close()

    private fun json(code: Int = 200, body: String) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    @Test fun `lists only models that support Live, without the models prefix`() = runTest {
        server.enqueue(json(body = """
            {"models":[
              {"name":"models/gemini-4-live","displayName":"Gemini 4 Live","supportedGenerationMethods":["bidiGenerateContent","countTokens"]},
              {"name":"models/gemini-4-flash","supportedGenerationMethods":["generateContent"]},
              {"name":"models/gemini-3.8-live-preview","supportedGenerationMethods":["bidiGenerateContent"]}
            ],"nextPageToken":"p2"}
        """.trimIndent()))
        server.enqueue(json(body = """{"models":[{"name":"models/gemini-4-live-lite","supportedGenerationMethods":["bidiGenerateContent"]}]}"""))
        val models = catalog.liveModels("k")
        assertThat(models.map { it.id }).containsExactly("gemini-4-live", "gemini-3.8-live-preview", "gemini-4-live-lite").inOrder()
        assertThat(models.first().displayName).isEqualTo("Gemini 4 Live")
        val first = server.takeRequest()
        assertThat(first.headers["x-goog-api-key"]).isEqualTo("k")
        assertThat(first.url.encodedPath).isEqualTo("/v1beta/models")
        assertThat(server.takeRequest().url.queryParameter("pageToken")).isEqualTo("p2")
    }

    @Test fun `an invalid key is reported as such`() = runTest {
        server.enqueue(json(400, """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}"""))
        val e = assertThrows(CatalogException::class.java) { kotlinx.coroutines.runBlocking { catalog.liveModels("bad") } }
        assertThat(e.kind).isEqualTo(CatalogException.Kind.InvalidKey)
    }

    @Test fun `forbidden and quota errors are distinguished`() = runTest {
        server.enqueue(json(429, """{"error":{"code":429,"message":"quota","status":"RESOURCE_EXHAUSTED"}}"""))
        val e = assertThrows(CatalogException::class.java) { kotlinx.coroutines.runBlocking { catalog.liveModels("k") } }
        assertThat(e.kind).isEqualTo(CatalogException.Kind.RateLimited)
    }

    @Test fun `voices are paged and parsed from snake case`() = runTest {
        server.enqueue(json(body = """
            {"voices":[{"id":"kore","type":"prebuilt","display_name":"Kore","language_code":"en","region_code":"US","accent":"General American","persona":"Firm","context":"","gender":"female","pitch":"mid","description":"Firm and clear"}],
             "next_page_token":"n"}
        """.trimIndent()))
        server.enqueue(json(body = """{"voices":[{"id":"puck","display_name":"Puck","language_code":"en","gender":"male","description":"Upbeat"}]}"""))
        val voices = catalog.voices("k")
        assertThat(voices.map { it.id }).containsExactly("kore", "puck").inOrder()
        assertThat(voices[0]).isEqualTo(Voice("kore", "Kore", "en", "US", "General American", "female", "Firm and clear"))
        val first = server.takeRequest()
        assertThat(first.url.encodedPath).isEqualTo("/v1beta/voices")
        assertThat(first.url.queryParameter("type")).isEqualTo("prebuilt")
        assertThat(server.takeRequest().url.queryParameter("pageToken")).isEqualTo("n")
    }

    @Test fun `voice search matches name, language, accent and description`() {
        val v = listOf(
            Voice("kore", "Kore", "en", "US", "General American", "female", "Firm and clear"),
            Voice("zofia", "Zofia", "pl", "PL", "Warsaw", "female", "Warm, calm"),
        )
        assertThat(VoiceSearch.filter(v, "")).isEqualTo(v)
        assertThat(VoiceSearch.filter(v, "pl").map { it.id }).containsExactly("zofia")
        assertThat(VoiceSearch.filter(v, "calm").map { it.id }).containsExactly("zofia")
        assertThat(VoiceSearch.filter(v, "american firm").map { it.id }).containsExactly("kore")
        assertThat(VoiceSearch.filter(v, "KORE").map { it.id }).containsExactly("kore")
    }
}
