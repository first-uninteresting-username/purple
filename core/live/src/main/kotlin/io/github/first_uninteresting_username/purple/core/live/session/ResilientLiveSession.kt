package io.github.first_uninteresting_username.purple.core.live.session

import io.github.first_uninteresting_username.purple.core.tools.ToolResponse
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class ReconnectCause { GoAway, Dropped, Reconfigure }

/** What the session controller sees: Live events plus connection lifecycle. */
sealed interface SessionSignal {
    data class Event(val event: LiveEvent) : SessionSignal
    data class Reconnecting(val cause: ReconnectCause) : SessionSignal
    /** setupComplete on a replacement connection (the first one arrives as Event(SetupComplete)). */
    data object Reconnected : SessionSignal
    data class Failed(val failure: LiveFailure, val message: String) : SessionSignal
    data object Ended : SessionSignal
}

/**
 * Keeps one logical session alive across Live connections (PLAN.md "Session lifecycle details"):
 * - tracks the latest resumption handle;
 * - on GoAway, switches to a new connection at the next turn boundary (or just before the deadline);
 * - on a dropped connection, retries with backoff and the handle;
 * - [changeThinking] resumes or reseeds depending on the thinking mode (docs/verify.md (b)).
 * Audio sent while switching is dropped; tool responses and context updates are queued.
 */
class ResilientLiveSession(
    private val connector: LiveConnector,
    initialSetup: LiveSetup,
    private val scope: CoroutineScope,
    private val retryDelays: List<Duration> = listOf(500.milliseconds, 1.seconds, 2.seconds, 4.seconds),
    private val goAwayMargin: Duration = 3.seconds,
    private val goAwayFallback: Duration = 50.seconds,
    /** Earlier turns for the first connection (a continued conversation from history). */
    private val initialSeed: List<HistoryTurn>? = null,
) {
    private val out = Channel<SessionSignal>(Channel.UNLIMITED)
    val signals: Flow<SessionSignal> = out.receiveAsFlow()

    @Volatile var setup: LiveSetup = initialSetup
        private set
    @Volatile var resumptionHandle: String? = initialSetup.resumptionHandle
        private set

    @Volatile private var current: LiveSession? = null
    @Volatile private var ready = false
    @Volatile private var closing = false
    private val control = Channel<Outcome>(Channel.CONFLATED)
    private val pendingMutex = Mutex()
    private val pending = mutableListOf<suspend (LiveSession) -> Unit>()
    private var job: Job? = null

    private sealed interface Outcome {
        data object Close : Outcome
        data object Switch : Outcome
        data class Dropped(val failure: LiveFailure?, val message: String) : Outcome
        /** [instructionChanged]: a resumed session keeps its old instruction, so a context update follows setup. */
        data class Reconfigure(val setup: LiveSetup, val seed: List<HistoryTurn>?, val instructionChanged: Boolean = false) : Outcome
    }

    fun start() {
        check(job == null) { "already started" }
        job = scope.launch { run() }
    }

    suspend fun sendAudio(pcm16k: ByteArray) = live { it.sendAudio(pcm16k) }
    suspend fun sendVideoFrame(jpeg: ByteArray) = live { it.sendVideoFrame(jpeg) }
    suspend fun sendText(text: String) = queued { it.sendText(text) }
    suspend fun sendToolResponses(responses: List<ToolResponse>) = queued { it.sendToolResponses(responses) }

    /** E.g. lock state changed → new tool set; falls back to a resumed reconnect if unsupported. */
    suspend fun updateContext(systemInstruction: String? = null, tools: LiveTools? = null, supported: Boolean = true) {
        setup = setup.copy(systemInstruction = systemInstruction ?: setup.systemInstruction, tools = tools ?: setup.tools)
        if (supported) queued { it.updateContext(systemInstruction, tools) } else control.trySend(Outcome.Reconfigure(setup, null))
    }

    /**
     * "Think harder": [tools] must match the new level's rules; [systemInstruction] (reply length
     * follows the level) replaces the current one; [history] is read only if reseeding.
     */
    fun changeThinking(level: ThinkingLevel?, tools: LiveTools, systemInstruction: String? = null, history: () -> List<HistoryTurn>): ThinkingSwitch {
        val plan = ThinkingSwitch.plan(setup.thinkingLevel, level)
        val next = setup.copy(thinkingLevel = level, tools = tools, systemInstruction = systemInstruction ?: setup.systemInstruction)
        when (plan) {
            ThinkingSwitch.None -> setup = next
            ThinkingSwitch.Resume -> control.trySend(Outcome.Reconfigure(next, null, instructionChanged = systemInstruction != null))
            ThinkingSwitch.Reseed -> control.trySend(Outcome.Reconfigure(next, history()))
        }
        return plan
    }

    /** Proactive Video is part of the setup: reconnect with the resumption handle and the new flag. */
    fun changeProactiveVideo(on: Boolean) {
        if (setup.proactiveVideo == on) return
        control.trySend(Outcome.Reconfigure(setup.copy(proactiveVideo = on), null))
    }

    suspend fun close() {
        closing = true
        control.trySend(Outcome.Close)
        job?.join()
    }

    private suspend fun live(block: suspend (LiveSession) -> Unit) {
        val s = current ?: return
        if (!ready) return
        try { block(s) } catch (e: CancellationException) { throw e } catch (_: Exception) { /* socket going away; reconnect handles it */ }
    }

    private suspend fun queued(block: suspend (LiveSession) -> Unit) {
        val s = pendingMutex.withLock {
            val s = current?.takeIf { ready }
            if (s == null) pending += block
            s
        } ?: return
        try { block(s) } catch (e: CancellationException) { throw e } catch (_: Exception) {
            pendingMutex.withLock { pending += block }
        }
    }

    private suspend fun flushPending(s: LiveSession) {
        val items = pendingMutex.withLock { ready = true; pending.toList().also { pending.clear() } }
        for (b in items) try { b(s) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
    }

    private suspend fun run() {
        var attempt = 0
        var reconnecting: ReconnectCause? = null
        var seed: List<HistoryTurn>? = initialSeed?.takeIf { it.isNotEmpty() }
        while (true) {
            val s = try {
                connector.connect(setup.copy(resumptionHandle = resumptionHandle))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (closing) { out.send(SessionSignal.Ended); out.close(); return }
                val f = LiveErrors.fromThrowable(e)
                if (f == LiveFailure.ResumeRejected && resumptionHandle != null) { resumptionHandle = null; continue }
                if (f.retryable && attempt < retryDelays.size) {
                    if (reconnecting == null) { reconnecting = ReconnectCause.Dropped; out.send(SessionSignal.Reconnecting(ReconnectCause.Dropped)) }
                    delay(retryDelays[attempt++])
                    continue
                }
                out.send(SessionSignal.Failed(f, e.message ?: f.name)); out.close(); return
            }
            current = s
            val outcome = if (closing) Outcome.Close.also { runCatching { s.close() } } else pump(s, reconnecting != null, seed)
            seed = null
            pendingMutex.withLock { ready = false }
            when (val o = if (closing) Outcome.Close else outcome) {
                Outcome.Close -> { out.send(SessionSignal.Ended); out.close(); return }
                Outcome.Switch -> { reconnecting = ReconnectCause.GoAway; attempt = 0 }
                is Outcome.Reconfigure -> {
                    setup = o.setup
                    if (o.seed != null) { resumptionHandle = null; seed = o.seed }
                    else if (o.instructionChanged) {
                        val instruction = o.setup.systemInstruction
                        pendingMutex.withLock { pending.add(0) { it.updateContext(instruction, null) } }
                    }
                    reconnecting = ReconnectCause.Reconfigure
                    out.send(SessionSignal.Reconnecting(ReconnectCause.Reconfigure))
                    attempt = 0
                }
                is Outcome.Dropped -> {
                    val f = o.failure
                    if (f == LiveFailure.ResumeRejected) { resumptionHandle = null }
                    else if (f != null && !f.retryable) { out.send(SessionSignal.Failed(f, o.message)); out.close(); return }
                    if (reconnecting == null || reconnecting == ReconnectCause.GoAway) {
                        reconnecting = ReconnectCause.Dropped; out.send(SessionSignal.Reconnecting(ReconnectCause.Dropped))
                    }
                    if (attempt >= retryDelays.size) {
                        out.send(SessionSignal.Failed(f ?: LiveFailure.Network, o.message)); out.close(); return
                    }
                    delay(retryDelays[attempt++])
                }
            }
        }
    }

    /** Runs one connection until it ends; returns why. */
    private suspend fun pump(s: LiveSession, isReconnect: Boolean, seed: List<HistoryTurn>?): Outcome = coroutineScope {
        val result = CompletableDeferred<Outcome>()
        var goAway = false
        launch {
            try {
                s.events.collect { e ->
                    when (e) {
                        LiveEvent.SetupComplete -> {
                            if (seed != null) s.seedHistory(seed)
                            out.send(if (isReconnect) SessionSignal.Reconnected else SessionSignal.Event(e))
                            flushPending(s)
                        }
                        is LiveEvent.ResumptionHandle -> { resumptionHandle = e.handle; out.send(SessionSignal.Event(e)) }
                        is LiveEvent.GoAway -> {
                            out.send(SessionSignal.Event(e))
                            if (!goAway) {
                                goAway = true
                                out.send(SessionSignal.Reconnecting(ReconnectCause.GoAway))
                                val wait = e.timeLeft?.minus(goAwayMargin)?.coerceAtLeast(Duration.ZERO) ?: goAwayFallback
                                launch { delay(wait); result.complete(Outcome.Switch) }
                            }
                        }
                        is LiveEvent.TurnComplete -> {
                            out.send(SessionSignal.Event(e))
                            if (goAway) result.complete(Outcome.Switch)
                        }
                        else -> out.send(SessionSignal.Event(e))
                    }
                }
                result.complete(Outcome.Dropped(null, "connection closed"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                result.complete(Outcome.Dropped(LiveErrors.fromThrowable(e), e.message ?: "connection failed"))
            }
        }
        launch { result.complete(control.receive()) }
        val outcome = result.await()
        coroutineContext.cancelChildren()
        if (outcome !is Outcome.Dropped) {
            try { s.close() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        }
        current = null
        outcome
    }
}
