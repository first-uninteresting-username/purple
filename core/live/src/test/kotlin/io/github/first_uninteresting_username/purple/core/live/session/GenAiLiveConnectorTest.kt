package io.github.first_uninteresting_username.purple.core.live.session

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.FunctionDeclarationSpec
import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolResponse
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Test

class GenAiLiveConnectorTest {
    private val server = FakeLiveServer()
    private val baseUrl = server.start()
    private val connector = GenAiLiveConnector(apiKey = { "test-key" }, baseUrl = baseUrl)

    @After fun tearDown() = server.close()

    private val setup = LiveSetup(
        model = "gemini-4-live",
        systemInstruction = "You are Purple.",
        tools = LiveTools(
            functions = listOf(
                FunctionDeclarationSpec(
                    "quick_search", "search",
                    ToolSchema.obj(mapOf("query" to ToolSchema.string("q")), required = listOf("query")),
                    ToolBehavior.NonBlocking,
                ),
            ),
            googleSearch = true,
        ),
        voice = "achird",
        languageCode = "en-US",
        thinkingLevel = ThinkingLevel.LOW,
        resumptionHandle = "handle-1",
        proactiveVideo = true,
    )

    private fun <T> io(block: suspend () -> T): T = runBlocking { withTimeout(20_000) { withContext(Dispatchers.IO) { block() } } }

    @Test fun `setup message carries every configured field and the key as a header`() = io {
        val session = connector.connect(setup)
        val req = server.upgradeRequest()
        assertThat(req.url.encodedPath).isEqualTo("/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent")
        assertThat(req.headers["x-goog-api-key"]).isEqualTo("test-key")
        assertThat(req.url.toString()).doesNotContain("test-key")
        val s = server.nextClientMessage()["setup"]!!.jsonObject
        assertThat(s["model"]!!.jsonPrimitive.content).isEqualTo("models/gemini-4-live")
        val gc = s["generationConfig"]!!.jsonObject
        assertThat(gc["responseModalities"]!!.jsonArray.map { it.jsonPrimitive.content }).containsExactly("AUDIO")
        assertThat(gc["thinkingConfig"]!!.jsonObject["thinkingLevel"]!!.jsonPrimitive.content).isEqualTo("LOW")
        val speech = gc["speechConfig"]!!.jsonObject
        assertThat(speech["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!.jsonObject["voiceName"]!!.jsonPrimitive.content).isEqualTo("achird")
        assertThat(speech["languageCode"]!!.jsonPrimitive.content).isEqualTo("en-US")
        assertThat(s["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content).isEqualTo("You are Purple.")
        val tools = s["tools"]!!.jsonArray.map { it.jsonObject }
        assertThat(tools[0].keys).containsExactly("googleSearch")
        val fn = tools[1]["functionDeclarations"]!!.jsonArray[0].jsonObject
        assertThat(fn["name"]!!.jsonPrimitive.content).isEqualTo("quick_search")
        assertThat(fn["behavior"]!!.jsonPrimitive.content).isEqualTo("NON_BLOCKING")
        assertThat(fn["parameters"]!!.jsonObject["type"]!!.jsonPrimitive.content).isEqualTo("OBJECT")
        assertThat(fn["parameters"]!!.jsonObject["properties"]!!.jsonObject["query"]!!.jsonObject["type"]!!.jsonPrimitive.content).isEqualTo("STRING")
        assertThat(s["sessionResumption"]!!.jsonObject["handle"]!!.jsonPrimitive.content).isEqualTo("handle-1")
        assertThat(s.keys).containsAtLeast("inputAudioTranscription", "outputAudioTranscription", "contextWindowCompression")
        assertThat(s["contextWindowCompression"]!!.jsonObject.keys).contains("slidingWindow")
        assertThat(s["proactivity"]!!.jsonObject["proactiveVideo"]!!.jsonPrimitive.content).isEqualTo("true")
        session.close()
    }

    @Test fun `replays a recorded gemini-4-live tool-call session`() = io {
        val blocks = server.fixtureBlocks("tool_call_session.jsonl")
        val session = connector.connect(setup.copy(thinkingLevel = null, resumptionHandle = null))
        server.nextClientMessage() // setup
        blocks[0].forEach(server::send) // setupComplete
        assertThat(session.events.first()).isEqualTo(LiveEvent.SetupComplete)
        session.sendText("What's my battery level? Use the tool.")
        assertThat(server.nextClientMessage()["realtimeInput"]!!.jsonObject["text"]!!.jsonPrimitive.content).contains("battery")
        blocks[1].forEach(server::send)
        val untilTool = session.events.takeWhile { it !is LiveEvent.ToolCalls }.toList()
        assertThat(untilTool.filterIsInstance<LiveEvent.ResumptionHandle>()).isNotEmpty()
        // the tool call itself was consumed by takeWhile; the recording has exactly one
        val call = blocks[1].first { it.contains("toolCall") }
        val id = Regex("\"id\": ?\"([^\"]+)\"").find(call)!!.groupValues[1]
        session.sendToolResponses(listOf(ToolResponse(id, "get_device_battery", JsonObject(mapOf("battery_percent" to JsonPrimitive(73))), ResultScheduling.WhenIdle)))
        val fr = server.nextClientMessage()["toolResponse"]!!.jsonObject["functionResponses"]!!.jsonArray[0].jsonObject
        assertThat(fr["id"]!!.jsonPrimitive.content).isEqualTo(id)
        assertThat(fr["response"]!!.jsonObject["battery_percent"]!!.jsonPrimitive.content).isEqualTo("73")
        assertThat(fr["scheduling"]!!.jsonPrimitive.content).isEqualTo("WHEN_IDLE")
        blocks[2].forEach(server::send)
        val rest = session.events.takeWhile { it !is LiveEvent.TurnComplete }.toList()
        assertThat(rest.filterIsInstance<LiveEvent.Audio>()).isNotEmpty()
        val transcript = rest.filterIsInstance<LiveEvent.OutputTranscript>().joinToString("") { it.text }
        assertThat(transcript).contains("73")
        assertThat(rest).contains(LiveEvent.GenerationComplete)
        session.close()
    }

    @Test fun `usage metadata and turn complete from one message`() = io {
        val session = connector.connect(setup)
        server.nextClientMessage()
        server.send(
            """{"serverContent":{"turnComplete":true,"interactionStatus":"IDLE"},"usageMetadata":{"promptTokenCount":128,"responseTokenCount":34,
               "promptTokensDetails":[{"modality":"TEXT","tokenCount":53},{"modality":"AUDIO","tokenCount":41}],
               "responseTokensDetails":[{"modality":"AUDIO","tokenCount":34}],"thoughtsTokenCount":32}}""".replace("\n", ""),
        )
        val evs = session.events.take(2).toList()
        assertThat(evs[0]).isEqualTo(LiveEvent.TurnComplete(idle = true))
        assertThat(evs[1]).isEqualTo(
            LiveEvent.Usage(LiveUsage(128, mapOf("TEXT" to 53, "AUDIO" to 41), 34, mapOf("AUDIO" to 34), 32, 0)),
        )
        session.close()
    }

    @Test fun `go away, cancellation, interruption and grounding map to events`() = io {
        val session = connector.connect(setup)
        server.nextClientMessage()
        server.send("""{"serverContent":{"interrupted":true}}""")
        server.send("""{"toolCallCancellation":{"ids":["a","b"]}}""")
        server.send("""{"goAway":{"timeLeft":"50s"}}""")
        server.send("""{"serverContent":{"groundingMetadata":{"webSearchQueries":["f1 champion"],"groundingChunks":[{"web":{"uri":"https://x.example","title":"X"}}],"searchEntryPoint":{"renderedContent":"<div>chips</div>"}}}}""")
        val evs = session.events.take(4).toList()
        assertThat(evs[0]).isEqualTo(LiveEvent.Interrupted)
        assertThat(evs[1]).isEqualTo(LiveEvent.ToolCallsCancelled(listOf("a", "b")))
        assertThat((evs[2] as LiveEvent.GoAway).timeLeft?.inWholeSeconds).isEqualTo(50)
        assertThat(evs[3]).isEqualTo(LiveEvent.Grounding(listOf("f1 champion"), listOf(GroundingSource("https://x.example", "X")), "<div>chips</div>"))
        session.close()
    }

    @Test fun `context update and history seed wire format`() = io {
        val session = connector.connect(setup)
        server.nextClientMessage()
        session.updateContext(systemInstruction = "new", tools = LiveTools(emptyList(), googleSearch = false))
        val cu = server.nextClientMessage()["contextUpdate"]!!.jsonObject
        assertThat(cu["systemInstruction"]!!.jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content).isEqualTo("new")
        assertThat(cu["tools"]!!.jsonObject.keys).containsExactly("tools")
        session.seedHistory(listOf(HistoryTurn(true, "remember HERON"), HistoryTurn(false, "Okay.")))
        val cc = server.nextClientMessage()["clientContent"]!!.jsonObject
        assertThat(cc["turnComplete"]!!.jsonPrimitive.content).isEqualTo("false")
        assertThat(cc["turns"]!!.jsonArray.map { it.jsonObject["role"]!!.jsonPrimitive.content }).containsExactly("user", "model").inOrder()
        session.sendAudio(ByteArray(640))
        val audio = server.nextClientMessage()["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject
        assertThat(audio["mimeType"]!!.jsonPrimitive.content).isEqualTo("audio/pcm;rate=16000")
        session.close()
    }

    @Test fun `server close with invalid key maps to InvalidKey`() = io {
        val session = connector.connect(setup)
        server.nextClientMessage()
        server.closeWith(1007, "API key not valid. Please pass a valid API key.")
        val e = runCatching { session.events.toList() }.exceptionOrNull()
        assertThat(e).isInstanceOf(LiveException::class.java)
        assertThat((e as LiveException).failure).isEqualTo(LiveFailure.InvalidKey)
    }

    @Test fun `missing key fails before connecting`() = io {
        val e = runCatching { GenAiLiveConnector(apiKey = { null }, baseUrl = baseUrl).connect(setup) }.exceptionOrNull() as LiveException
        assertThat(e.failure).isEqualTo(LiveFailure.InvalidKey)
    }
}
