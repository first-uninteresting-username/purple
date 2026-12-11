package io.github.first_uninteresting_username.purple.core.t3

import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** One live connection to T3 Code (an open `/ws`); [T3Orchestration] over [T3RpcConnection] in the app. */
interface T3Link {
    fun shell(): Flow<ShellEvent>
    suspend fun launchThread(projectId: String, title: String, text: String, defaults: ThreadDefaults): String
    suspend fun sendMessage(threadId: String, text: String)
    /** An `orchestration.dispatchCommand` built by [T3Commands]. */
    suspend fun dispatch(command: kotlinx.serialization.json.JsonObject)
    /** Any read RPC (e.g. `server.getConfig`). */
    suspend fun call(method: String, payload: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonElement
    fun close()
}

/** Exponential backoff with jitter: 1, 2, 4, 8, 16, 30, 30 … s (±20%). */
class Backoff(private val base: Duration = 1.seconds, private val max: Duration = 30.seconds, private val random: Random = Random) {
    private var attempt = 0

    fun next(): Duration {
        val raw = base * (1 shl attempt.coerceAtMost(10)).toDouble()
        attempt++
        val capped = if (raw > max) max else raw
        return (capped.inWholeMilliseconds * (0.8 + 0.4 * random.nextDouble())).toLong().milliseconds
    }

    fun reset() { attempt = 0 }
}

sealed interface T3LinkState {
    data object Idle : T3LinkState
    data object Connecting : T3LinkState
    data object Connected : T3LinkState
    data class Retrying(val reason: String, val delay: Duration) : T3LinkState
    /** The token was revoked or expired: pair again. Not retried. */
    data object Unauthorized : T3LinkState
}

/**
 * Keeps one [T3Link] open while [start]ed (a Purple session is open), reconnecting with [Backoff];
 * mirrors the shell and emits [notices] for threads the user asked about ([watch]).
 */
class T3Live(
    private val scope: CoroutineScope,
    private val connect: suspend () -> T3Link,
    private val backoff: Backoff = Backoff(),
) {
    private val _state = MutableStateFlow<T3LinkState>(T3LinkState.Idle)
    val state: StateFlow<T3LinkState> = _state.asStateFlow()
    private val _shell = MutableStateFlow<T3Shell?>(null)
    val shell: StateFlow<T3Shell?> = _shell.asStateFlow()
    private val _notices = MutableSharedFlow<ThreadNotice>(extraBufferCapacity = 16)
    val notices: SharedFlow<ThreadNotice> = _notices.asSharedFlow()
    private val watched = mutableSetOf<String>()
    private var job: Job? = null
    @Volatile private var link: T3Link? = null

    fun watch(threadId: String) = synchronized(watched) { watched += threadId }

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch { run() }
    }

    fun stop() {
        job?.cancel()
        job = null
        link?.close()
        link = null
        _state.value = T3LinkState.Idle
    }

    /** The open link, waiting (up to the caller's timeout) for a connection. */
    suspend fun link(): T3Link {
        start()
        state.first { it == T3LinkState.Connected || it == T3LinkState.Unauthorized }
        if (state.value == T3LinkState.Unauthorized) throw T3Exception(T3Failure.Unauthorized, "Pair Purple with T3 Code again")
        return link ?: throw T3Exception(T3Failure.Network, "Not connected to T3 Code")
    }

    /** The current shell, waiting for the first snapshot. */
    suspend fun currentShell(): T3Shell {
        start()
        return shell.filterNotNull().first()
    }

    private suspend fun run() {
        while (true) {
            _state.value = T3LinkState.Connecting
            val reason = try {
                val l = connect()
                link = l
                l.shell().collect { e ->
                    if (e is ShellEvent.Snapshot) {
                        _state.value = T3LinkState.Connected
                        backoff.reset()
                    }
                    onEvent(e)
                }
                "stream ended"
            } catch (e: CancellationException) {
                throw e
            } catch (e: T3Exception) {
                if (e.failure == T3Failure.Unauthorized || e.failure == T3Failure.ScopeMissing) {
                    _state.value = T3LinkState.Unauthorized
                    link = null
                    return
                }
                e.message ?: e.failure.name
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
            link?.close()
            link = null
            val wait = backoff.next()
            _state.value = T3LinkState.Retrying(reason, wait)
            delay(wait)
        }
    }

    private fun onEvent(e: ShellEvent) {
        val before = _shell.value
        if (e is ShellEvent.ThreadUpdated && before != null && synchronized(watched) { e.thread.id in watched }) {
            ThreadNotices.between(before.threads.firstOrNull { it.id == e.thread.id }, e.thread)?.let { _notices.tryEmit(it) }
        }
        _shell.value = if (e is ShellEvent.Snapshot) e.shell else before?.apply(e)
    }
}
