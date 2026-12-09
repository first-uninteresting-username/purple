package io.github.first_uninteresting_username.purple.core.live.session

import io.github.first_uninteresting_username.purple.core.tools.FunctionDeclarationSpec
import io.github.first_uninteresting_username.purple.core.tools.ToolCall
import io.github.first_uninteresting_username.purple.core.tools.ToolResponse
import kotlin.time.Duration
import kotlinx.coroutines.flow.Flow

/** `generationConfig.thinkingConfig.thinkingLevel`; null in [LiveSetup] = omit (fast default). */
enum class ThinkingLevel { MINIMAL, LOW, MEDIUM, HIGH }

data class LiveTools(val functions: List<FunctionDeclarationSpec>, val googleSearch: Boolean)

/** Everything a Live connection is opened with (PLAN.md "Session lifecycle details"). */
data class LiveSetup(
    val model: String,
    val systemInstruction: String,
    val tools: LiveTools,
    val voice: String? = null,
    val languageCode: String? = null,
    val thinkingLevel: ThinkingLevel? = null,
    val resumptionHandle: String? = null,
    val proactiveVideo: Boolean = false,
    val transcription: Boolean = true,
    val contextCompression: Boolean = true,
)

/** A previous turn used to seed a fresh session (thinking-mode switch, see docs/verify.md (b)). */
data class HistoryTurn(val fromUser: Boolean, val text: String)

data class LiveUsage(
    val promptTokens: Int,
    val promptByModality: Map<String, Int>,
    val responseTokens: Int,
    val responseByModality: Map<String, Int>,
    val thoughtsTokens: Int,
    val toolUsePromptTokens: Int,
)

data class GroundingSource(val uri: String, val title: String?)

sealed interface LiveEvent {
    data object SetupComplete : LiveEvent
    data class InputTranscript(val text: String) : LiveEvent
    data class OutputTranscript(val text: String) : LiveEvent
    /** 16-bit mono PCM, 24 kHz. */
    class Audio(val pcm: ByteArray) : LiveEvent
    data object Interrupted : LiveEvent
    data object GenerationComplete : LiveEvent
    /** [idle] = `interactionStatus` IDLE (thinking modes); null when not sent. */
    data class TurnComplete(val idle: Boolean?) : LiveEvent
    data class ToolCalls(val calls: List<ToolCall>) : LiveEvent
    data class ToolCallsCancelled(val ids: List<String>) : LiveEvent
    data class GoAway(val timeLeft: Duration?) : LiveEvent
    data class ResumptionHandle(val handle: String) : LiveEvent
    data class Usage(val usage: LiveUsage) : LiveEvent
    data class VoiceActivity(val start: Boolean) : LiveEvent
    /** Google Search grounding; [searchEntryPointHtml] must be rendered (Search Suggestions). */
    data class Grounding(val queries: List<String>, val sources: List<GroundingSource>, val searchEntryPointHtml: String?) : LiveEvent
}

/**
 * One Live connection. [events] is a single-collector flow: it completes when the socket closes
 * normally and throws [LiveException] on an abnormal close.
 */
interface LiveSession {
    val events: Flow<LiveEvent>
    suspend fun sendAudio(pcm16k: ByteArray)
    suspend fun sendVideoFrame(jpeg: ByteArray)
    suspend fun sendText(text: String)
    /** Prior turns as context (`clientContent`, `turnComplete = false`). */
    suspend fun seedHistory(turns: List<HistoryTurn>)
    suspend fun sendToolResponses(responses: List<ToolResponse>)
    /** `contextUpdate`: only non-null parts change; [tools] replaces the active set. */
    suspend fun updateContext(systemInstruction: String? = null, tools: LiveTools? = null)
    suspend fun close()
}

fun interface LiveConnector {
    suspend fun connect(setup: LiveSetup): LiveSession
}

enum class LiveFailure(val retryable: Boolean) {
    InvalidKey(false),
    ModelUnavailable(false),
    QuotaExceeded(false),
    NoNetworkPermission(false),
    /** The server refused to resume (e.g. different thinking mode). Start a new session instead. */
    ResumeRejected(false),
    /** We sent something the server didn't accept: a bug. */
    Protocol(false),
    Network(true),
    Server(true),
}

class LiveException(val failure: LiveFailure, message: String, cause: Throwable? = null) : Exception(message, cause)

/** Maps a WebSocket close (code + reason) to a failure; see docs/verify.md "Live failure modes". */
object LiveErrors {
    fun fromClose(code: Int, reason: String?): LiveFailure {
        val r = reason.orEmpty().lowercase()
        return when {
            "api key" in r -> LiveFailure.InvalidKey
            "cannot resume" in r -> LiveFailure.ResumeRejected
            code == 1008 && ("not found" in r || "not supported" in r) -> LiveFailure.ModelUnavailable
            "quota" in r || "rate limit" in r || "resource_exhausted" in r || "resource exhausted" in r -> LiveFailure.QuotaExceeded
            code == 1007 -> LiveFailure.Protocol
            code == 1008 && "permission" in r -> LiveFailure.InvalidKey
            code == 1000 || code == 1001 || code == 1006 -> LiveFailure.Network
            else -> LiveFailure.Server
        }
    }

    /** Exceptions raised while connecting or reading (no close frame). */
    fun fromThrowable(t: Throwable): LiveFailure = when {
        t is LiveException -> t.failure
        // Android without INTERNET (GrapheneOS Network toggle off): socket creation is denied.
        generateSequence(t) { it.cause }.any { it is SecurityException || (it.message ?: "").contains("EACCES") || (it.message ?: "").contains("Permission denied") } ->
            LiveFailure.NoNetworkPermission
        else -> LiveFailure.Network
    }
}
