package io.github.first_uninteresting_username.purple.session

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.data.cost.CostTracker
import io.github.first_uninteresting_username.purple.core.data.db.CostProvider
import io.github.first_uninteresting_username.purple.core.live.session.LiveEvent
import io.github.first_uninteresting_username.purple.core.live.session.SetupInput
import io.github.first_uninteresting_username.purple.core.live.state.Presence
import io.github.first_uninteresting_username.purple.core.tools.ToolCall
import io.github.first_uninteresting_username.purple.core.tools.ToolRegistry
import io.github.first_uninteresting_username.purple.core.tools.exa.ExaSource
import io.github.first_uninteresting_username.purple.feature.sheet.SourceCard
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

/** N14: Exa tools run through the controller end to end: tool call → Exa → sources + cost in the sheet. */
@OptIn(ExperimentalCoroutinesApi::class)
class ExaWiringTest {
    private val server = MockWebServer()
    private val connector = FakeConnector()
    private val audio = FakeAudio()
    private val usage = FakeUsageDao()

    @Before fun setUp() = server.start()
    @After fun tearDown() = server.close()

    @Test fun `source cards show the domain without www`() {
        assertThat(ExaWiring.card(ExaSource("https://www.bbc.co.uk/news/x", "News")))
            .isEqualTo(SourceCard("https://www.bbc.co.uk/news/x", "News", "bbc.co.uk"))
        assertThat(ExaWiring.card(ExaSource("not a url", null)).domain).isEqualTo("not a url")
    }

    @Test fun `cost labels`() {
        assertThat(ExaWiring.costLabel(0.0)).isNull()
        assertThat(ExaWiring.costLabel(0.0042)).isEqualTo("\$0.004 this conversation")
        assertThat(ExaWiring.costLabel(0.0004)).isEqualTo("<\$0.001 this conversation")
        assertThat(ExaWiring.costLabel(1.23456)).isEqualTo("\$1.235 this conversation")
    }

    @Test fun `quick_search fills source cards and records Exa and Gemini cost`() = runTest {
        server.enqueue(
            MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(
                """{"requestId":"r1","results":[{"id":"1","url":"https://www.example.com/w","title":"Warsaw weather","highlights":["Sunny"]}],
                   "costDollars":{"total":0.004}}""",
            ).build(),
        )
        lateinit var controller: SessionController
        val exa = ExaWiring.tools(OkHttpClient(), apiKey = { "exa-test" }, controller = { controller }, baseUrl = server.url("/"))
        controller = SessionController(
            scope = backgroundScope,
            connector = connector,
            audio = audio,
            config = {
                SessionConfig(
                    SetupInput(
                        model = "gemini-4-live", voice = null, languageCode = null, thinking = null, memories = emptyList(),
                        now = ZonedDateTime.of(2026, 12, 10, 8, 0, 0, 0, ZoneOffset.UTC), locale = Locale.UK, customInstructions = "",
                        registry = ToolRegistry(exa.all), locked = false, googleGrounding = false, proactiveVideo = false,
                    ),
                    silenceTimeout = 10.seconds,
                )
            },
            costTracker = CostTracker(usage, Clock.fixed(Instant.parse("2026-12-10T08:00:00Z"), ZoneOffset.UTC)),
            lockState = { false },
            unlocker = { false },
        )
        controller.start()
        runCurrent()
        val s = connector.last
        assertThat(s.setup.tools.functions.map { it.name }).contains("quick_search")
        s.emit(LiveEvent.SetupComplete)
        s.emit(LiveEvent.ToolCalls(listOf(ToolCall("q1", "quick_search", JsonObject(mapOf("query" to JsonPrimitive("weather warsaw")))))))
        runCurrent()
        // Exa runs on Dispatchers.IO (real thread): wait for the response to come back.
        val deadline = System.currentTimeMillis() + 5_000
        while (s.toolResponses.isEmpty() && System.currentTimeMillis() < deadline) { Thread.sleep(10); runCurrent() }
        runCurrent()

        assertThat(server.takeRequest().headers["x-api-key"]).isEqualTo("exa-test")
        assertThat(s.toolResponses.single().response.toString()).contains("Warsaw weather")
        assertThat(controller.ui.value.sources).containsExactly(SourceCard("https://www.example.com/w", "Warsaw weather", "example.com"))
        assertThat(usage.rows.single { it.provider == CostProvider.EXA }.costUsd).isWithin(1e-9).of(0.004)
        assertThat(controller.ui.value.cost).isEqualTo("\$0.004 this conversation")
        assertThat(controller.ui.value.presence).isEqualTo(Presence.Listening)
    }
}
