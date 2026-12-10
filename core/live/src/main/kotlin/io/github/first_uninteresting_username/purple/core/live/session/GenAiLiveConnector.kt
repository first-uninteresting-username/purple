package io.github.first_uninteresting_username.purple.core.live.session

import com.google.genai.kotlin.Client
import com.google.genai.kotlin.GenAiApiException
import com.google.genai.kotlin.LiveSession as SdkSession
import com.google.genai.kotlin.types.AudioTranscriptionConfig
import com.google.genai.kotlin.types.Behavior
import com.google.genai.kotlin.types.Blob
import com.google.genai.kotlin.types.Content
import com.google.genai.kotlin.types.ContextWindowCompressionConfig
import com.google.genai.kotlin.types.FunctionDeclaration
import com.google.genai.kotlin.types.FunctionResponse
import com.google.genai.kotlin.types.FunctionResponseScheduling
import com.google.genai.kotlin.types.GoogleSearch
import com.google.genai.kotlin.types.HttpOptions
import com.google.genai.kotlin.types.InteractionStatus
import com.google.genai.kotlin.types.LiveClientContextUpdate
import com.google.genai.kotlin.types.LiveClientContextUpdateTools
import com.google.genai.kotlin.types.LiveConnectConfig
import com.google.genai.kotlin.types.LiveServerMessage
import com.google.genai.kotlin.types.Modality
import com.google.genai.kotlin.types.ModalityTokenCount
import com.google.genai.kotlin.types.Part
import com.google.genai.kotlin.types.PrebuiltVoiceConfig
import com.google.genai.kotlin.types.ProactivityConfig
import com.google.genai.kotlin.types.Schema
import com.google.genai.kotlin.types.SessionResumptionConfig
import com.google.genai.kotlin.types.SlidingWindow
import com.google.genai.kotlin.types.SpeechConfig
import com.google.genai.kotlin.types.ThinkingConfig
import com.google.genai.kotlin.types.Tool
import com.google.genai.kotlin.types.VoiceActivityType
import com.google.genai.kotlin.types.VoiceConfig
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolCall
import io.github.first_uninteresting_username.purple.core.tools.ToolResponse
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import com.google.genai.kotlin.types.ThinkingLevel as SdkThinkingLevel

/**
 * [LiveConnector] on googleapis/kotlin-genai (verified on the JVM against gemini-4-live,
 * docs/verify.md (d)). [baseUrl] is overridable for the fake server in tests.
 */
class GenAiLiveConnector(
    private val apiKey: () -> String?,
    private val baseUrl: String? = null,
) : LiveConnector {

    override suspend fun connect(setup: LiveSetup): LiveSession {
        val key = apiKey()?.takeIf { it.isNotBlank() } ?: throw LiveException(LiveFailure.InvalidKey, "No Gemini API key set")
        // Live is only served on v1beta; the SDK defaults to v1 (404 on the socket).
        val client = Client(apiKey = key, httpOptions = HttpOptions(apiVersion = "v1beta", baseUrl = baseUrl))
        val session = try {
            client.live.connect(setup.model, GenAiMapping.config(setup))
        } catch (e: CancellationException) {
            client.close(); throw e
        } catch (e: GenAiApiException) {
            client.close(); throw LiveException(LiveErrors.fromClose(e.code, e.message), e.message ?: "connect failed", e)
        } catch (e: Exception) {
            client.close(); throw LiveException(LiveErrors.fromThrowable(e), e.message ?: "connect failed", e)
        }
        return GenAiLiveSession(client, session)
    }
}

private class GenAiLiveSession(private val client: Client, private val s: SdkSession) : LiveSession {
    override val events: Flow<LiveEvent> = flow {
        s.receive().collect { m -> GenAiMapping.events(m).forEach { emit(it) } }
    }.catch { e ->
        throw when (e) {
            is CancellationException -> e
            is GenAiApiException -> LiveException(LiveErrors.fromClose(e.code, e.message), e.message ?: "closed", e)
            else -> LiveException(LiveErrors.fromThrowable(e), e.message ?: "connection failed", e)
        }
    }

    override suspend fun sendAudio(pcm16k: ByteArray) = s.sendRealtimeInput(audio = Blob(data = pcm16k, mimeType = "audio/pcm;rate=16000"))
    override suspend fun sendVideoFrame(jpeg: ByteArray) = s.sendRealtimeInput(video = Blob(data = jpeg, mimeType = "image/jpeg"))
    override suspend fun sendText(text: String) = s.sendRealtimeInput(text = text)

    override suspend fun seedHistory(turns: List<HistoryTurn>) {
        if (turns.isEmpty()) return
        s.sendClientContent(
            turns = turns.map { Content(role = if (it.fromUser) "user" else "model", parts = listOf(Part(text = it.text))) },
            turnComplete = false,
        )
    }

    override suspend fun sendToolResponses(responses: List<ToolResponse>) {
        if (responses.isEmpty()) return
        s.sendToolResponse(responses.map { r ->
            FunctionResponse(id = r.id, name = r.name, response = r.response, scheduling = r.scheduling?.let { FunctionResponseScheduling(it.wire) })
        })
    }

    override suspend fun updateContext(systemInstruction: String?, tools: LiveTools?) {
        s.sendContextUpdate(
            LiveClientContextUpdate(
                systemInstruction = systemInstruction?.let(GenAiMapping::content),
                tools = tools?.let { LiveClientContextUpdateTools(tools = GenAiMapping.tools(it)) },
            ),
        )
    }

    override suspend fun close() {
        try {
            s.closeSession()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            s.close()
        } finally {
            client.close()
        }
    }
}

internal object GenAiMapping {
    private val json = Json { ignoreUnknownKeys = true }

    fun content(text: String) = Content(parts = listOf(Part(text = text)))

    fun tools(t: LiveTools): List<Tool> = buildList {
        if (t.googleSearch) add(Tool(googleSearch = GoogleSearch()))
        if (t.functions.isNotEmpty()) {
            add(Tool(functionDeclarations = t.functions.map { f ->
                FunctionDeclaration(
                    name = f.name,
                    description = f.description,
                    parameters = schema(f.parameters),
                    behavior = when (f.behavior) {
                        ToolBehavior.Blocking -> Behavior.BLOCKING
                        ToolBehavior.NonBlocking -> Behavior.NON_BLOCKING
                        null -> null
                    },
                )
            }))
        }
    }

    fun schema(o: JsonObject): Schema = json.decodeFromJsonElement(Schema.serializer(), o)

    fun config(s: LiveSetup) = LiveConnectConfig(
        responseModalities = listOf(Modality.AUDIO),
        speechConfig = if (s.voice != null || s.languageCode != null) {
            SpeechConfig(
                voiceConfig = s.voice?.let { VoiceConfig(prebuiltVoiceConfig = PrebuiltVoiceConfig(voiceName = it)) },
                languageCode = s.languageCode,
            )
        } else null,
        thinkingConfig = s.thinkingLevel?.let { ThinkingConfig(thinkingLevel = SdkThinkingLevel(it.name)) },
        systemInstruction = content(s.systemInstruction),
        tools = tools(s.tools).ifEmpty { null },
        sessionResumption = SessionResumptionConfig(handle = s.resumptionHandle),
        inputAudioTranscription = if (s.transcription) AudioTranscriptionConfig() else null,
        outputAudioTranscription = if (s.transcription) AudioTranscriptionConfig() else null,
        contextWindowCompression = if (s.contextCompression) ContextWindowCompressionConfig(slidingWindow = SlidingWindow()) else null,
        proactivity = if (s.proactiveVideo) ProactivityConfig(proactiveVideo = true) else null,
    )

    /** One server message can carry several things; order: input → output → turn state. */
    fun events(m: LiveServerMessage): List<LiveEvent> = buildList {
        if (m.setupComplete != null) add(LiveEvent.SetupComplete)
        m.voiceActivity?.voiceActivityType?.let { t ->
            if (t == VoiceActivityType.ACTIVITY_START) add(LiveEvent.VoiceActivity(true))
            if (t == VoiceActivityType.ACTIVITY_END) add(LiveEvent.VoiceActivity(false))
        }
        m.serverContent?.let { c ->
            if (c.interrupted == true) add(LiveEvent.Interrupted)
            c.inputTranscription?.text?.takeIf { it.isNotEmpty() }?.let { add(LiveEvent.InputTranscript(it)) }
            c.outputTranscription?.text?.takeIf { it.isNotEmpty() }?.let { add(LiveEvent.OutputTranscript(it)) }
            c.modelTurn?.parts.orEmpty().forEach { p ->
                val d = p.inlineData?.data
                if (d != null && p.inlineData?.mimeType.orEmpty().startsWith("audio/") && d.isNotEmpty()) add(LiveEvent.Audio(d))
            }
            c.groundingMetadata?.let { g ->
                add(
                    LiveEvent.Grounding(
                        queries = g.webSearchQueries.orEmpty(),
                        sources = g.groundingChunks.orEmpty().mapNotNull { ch -> ch.web?.uri?.let { GroundingSource(it, ch.web?.title) } },
                        searchEntryPointHtml = g.searchEntryPoint?.renderedContent,
                    ),
                )
            }
            if (c.generationComplete == true) add(LiveEvent.GenerationComplete)
            if (c.turnComplete == true) {
                add(LiveEvent.TurnComplete(c.interactionStatus?.let { it == InteractionStatus.IDLE }))
            }
        }
        m.toolCall?.functionCalls?.takeIf { it.isNotEmpty() }?.let { calls ->
            add(LiveEvent.ToolCalls(calls.map { ToolCall(it.id.orEmpty(), it.name.orEmpty(), JsonObject(it.args.orEmpty())) }))
        }
        m.toolCallCancellation?.ids?.takeIf { it.isNotEmpty() }?.let { add(LiveEvent.ToolCallsCancelled(it)) }
        m.goAway?.let { add(LiveEvent.GoAway(it.timeLeft)) }
        m.sessionResumptionUpdate?.let { u ->
            val h = u.newHandle
            if (u.resumable == true && !h.isNullOrEmpty()) add(LiveEvent.ResumptionHandle(h))
        }
        m.usageMetadata?.let { u ->
            add(
                LiveEvent.Usage(
                    LiveUsage(
                        promptTokens = u.promptTokenCount ?: 0,
                        promptByModality = modalities(u.promptTokensDetails),
                        responseTokens = u.responseTokenCount ?: 0,
                        responseByModality = modalities(u.responseTokensDetails),
                        thoughtsTokens = u.thoughtsTokenCount ?: 0,
                        toolUsePromptTokens = u.toolUsePromptTokenCount ?: 0,
                    ),
                ),
            )
        }
    }

    private fun modalities(d: List<ModalityTokenCount>?): Map<String, Int> =
        d.orEmpty().filter { it.modality != null }.groupBy { it.modality!!.value }.mapValues { (_, l) -> l.sumOf { it.tokenCount ?: 0 } }
}
