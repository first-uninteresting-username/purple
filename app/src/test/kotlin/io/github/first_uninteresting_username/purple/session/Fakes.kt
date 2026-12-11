package io.github.first_uninteresting_username.purple.session

import io.github.first_uninteresting_username.purple.core.audio.AssistantAudio
import io.github.first_uninteresting_username.purple.core.audio.AudioFocusState
import io.github.first_uninteresting_username.purple.core.data.db.ProviderCost
import io.github.first_uninteresting_username.purple.core.data.db.UsageDao
import io.github.first_uninteresting_username.purple.core.data.db.UsageEntity
import io.github.first_uninteresting_username.purple.core.live.session.HistoryTurn
import io.github.first_uninteresting_username.purple.core.live.session.LiveConnector
import io.github.first_uninteresting_username.purple.core.live.session.LiveEvent
import io.github.first_uninteresting_username.purple.core.live.session.LiveSession
import io.github.first_uninteresting_username.purple.core.live.session.LiveSetup
import io.github.first_uninteresting_username.purple.core.live.session.LiveTools
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolResponse
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonObject

class FakeLiveSession(val setup: LiveSetup) : LiveSession {
    private val ch = Channel<LiveEvent>(Channel.UNLIMITED)
    override val events: Flow<LiveEvent> = ch.consumeAsFlow()
    val audioSent = mutableListOf<ByteArray>()
    val toolResponses = mutableListOf<ToolResponse>()
    val contextUpdates = mutableListOf<Pair<String?, LiveTools?>>()
    val seeded = mutableListOf<List<HistoryTurn>>()
    val textSent = mutableListOf<String>()
    var closed = false

    fun emit(e: LiveEvent) { ch.trySend(e) }
    fun drop(e: Exception) { ch.close(e) }

    override suspend fun sendAudio(pcm16k: ByteArray) { audioSent += pcm16k }
    override suspend fun sendVideoFrame(jpeg: ByteArray) {}
    override suspend fun sendText(text: String) { textSent += text }
    override suspend fun seedHistory(turns: List<HistoryTurn>) { seeded += turns }
    override suspend fun sendToolResponses(responses: List<ToolResponse>) { toolResponses += responses }
    override suspend fun updateContext(systemInstruction: String?, tools: LiveTools?) { contextUpdates += systemInstruction to tools }
    override suspend fun close() { closed = true; ch.close() }
}

class FakeConnector : LiveConnector {
    val sessions = mutableListOf<FakeLiveSession>()
    var failWith: Exception? = null
    val last get() = sessions.last()

    override suspend fun connect(setup: LiveSetup): LiveSession {
        failWith?.let { failWith = null; throw it }
        return FakeLiveSession(setup).also { sessions += it }
    }
}

class FakeAudio : AssistantAudio {
    val mic = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    val played = mutableListOf<ByteArray>()
    var flushes = 0
    var turnEnds = 0
    var started = false
    var stopped = false
    /** Between start and stop (speaker + focus held). */
    var running = false
    override val inputLevel: StateFlow<Float> = MutableStateFlow(0f)
    override val outputLevel: StateFlow<Float> = MutableStateFlow(0f)
    override val focus = MutableStateFlow(AudioFocusState())
    override fun start() { started = true; stopped = false; running = true }
    override fun microphone(): Flow<ByteArray> = mic
    override fun play(pcm24k: ByteArray) { played += pcm24k }
    override fun endOfTurn() { turnEnds++ }
    override fun flush() { flushes++ }
    override fun stop() { stopped = true; running = false }
}

class FakeUsageDao : UsageDao {
    val rows = mutableListOf<UsageEntity>()
    override suspend fun insert(u: UsageEntity): Long { rows += u; return rows.size.toLong() }
    override suspend fun costByProvider(conversationId: Long) =
        rows.filter { it.conversationId == conversationId }.groupBy { it.provider }.map { (p, l) -> ProviderCost(p, l.sumOf { it.costUsd }) }
    override suspend fun totalBetween(from: Long, until: Long) = rows.filter { it.at in from until until }.sumOf { it.costUsd }
    override fun observeTotalBetween(from: Long, until: Long): Flow<Double> = flowOf(rows.sumOf { it.costUsd })
}

/** A tool whose result the test controls. */
class GatedTool(override val spec: ToolSpec) : Tool {
    val gate = kotlinx.coroutines.CompletableDeferred<ToolResult>()
    val calls = mutableListOf<JsonObject>()
    override suspend fun invoke(args: JsonObject): ToolResult { calls += args; return gate.await() }
}

class FakeHistoryStore(private val priors: Map<Long, io.github.first_uninteresting_username.purple.core.data.db.PriorConversation> = emptyMap()) :
    io.github.first_uninteresting_username.purple.core.data.db.HistoryStore {
    val log = mutableListOf<String>()
    override suspend fun startConversation(model: String, at: Long) = 1L.also { log += "start" }
    override suspend fun addTurn(conversationId: Long, speaker: io.github.first_uninteresting_username.purple.core.data.db.Speaker, text: String, at: Long) { log += "turn:$conversationId:$speaker:$text" }
    override suspend fun addSource(conversationId: Long, url: String, title: String?, kind: io.github.first_uninteresting_username.purple.core.data.db.SourceKind, at: Long) { log += "source:$conversationId:$url" }
    override suspend fun toolStarted(conversationId: Long, callId: String, name: String, argsJson: String, at: Long) { log += "tool:$conversationId:$name" }
    override suspend fun toolFinished(conversationId: Long, callId: String, status: io.github.first_uninteresting_username.purple.core.data.db.ToolCallStatus, resultJson: String?, at: Long) {}
    override suspend fun endConversation(conversationId: Long, at: Long, title: String?) { log += "end:$conversationId" }
    override suspend fun prior(conversationId: Long) = priors[conversationId]
}
