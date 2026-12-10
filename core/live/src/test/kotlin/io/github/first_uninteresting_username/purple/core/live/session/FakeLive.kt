package io.github.first_uninteresting_username.purple.core.live.session

import io.github.first_uninteresting_username.purple.core.tools.ToolResponse
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/** Scriptable in-memory Live connection. Push events with [emit]; end with [drop] / [fail]. */
class FakeLiveSession(val setup: LiveSetup) : LiveSession {
    private val ch = Channel<Result<LiveEvent>>(Channel.UNLIMITED)
    val sent = mutableListOf<String>()
    var closed = false

    override val events: Flow<LiveEvent> = kotlinx.coroutines.flow.flow {
        for (r in ch) emit(r.getOrThrow())
    }

    fun emit(e: LiveEvent) { ch.trySend(Result.success(e)) }
    fun drop() { ch.close() }
    fun fail(f: LiveFailure) { ch.trySend(Result.failure(LiveException(f, "fake $f"))); ch.close() }

    override suspend fun sendAudio(pcm16k: ByteArray) { sent += "audio:${pcm16k.size}" }
    override suspend fun sendVideoFrame(jpeg: ByteArray) { sent += "video:${jpeg.size}" }
    override suspend fun sendText(text: String) { sent += "text:$text" }
    override suspend fun seedHistory(turns: List<HistoryTurn>) { sent += "seed:${turns.size}" }
    override suspend fun sendToolResponses(responses: List<ToolResponse>) { sent += "tool:${responses.joinToString { it.id }}" }
    override suspend fun updateContext(systemInstruction: String?, tools: LiveTools?) { sent += "context:${systemInstruction != null}:${tools != null}" }
    override suspend fun close() { closed = true; ch.close() }
}

class FakeConnector : LiveConnector {
    val sessions = mutableListOf<FakeLiveSession>()
    /** Failures to throw on the next connect calls, in order. */
    val connectFailures = ArrayDeque<LiveFailure>()
    var autoSetupComplete = true

    override suspend fun connect(setup: LiveSetup): LiveSession {
        connectFailures.removeFirstOrNull()?.let { throw LiveException(it, "connect $it") }
        return FakeLiveSession(setup).also {
            sessions += it
            if (autoSetupComplete) it.emit(LiveEvent.SetupComplete)
        }
    }

    val last get() = sessions.last()
}
