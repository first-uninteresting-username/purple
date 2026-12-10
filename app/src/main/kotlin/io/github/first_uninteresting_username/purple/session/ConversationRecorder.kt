package io.github.first_uninteresting_username.purple.session

import io.github.first_uninteresting_username.purple.core.data.db.HistoryStore
import io.github.first_uninteresting_username.purple.core.data.db.SourceKind
import io.github.first_uninteresting_username.purple.core.data.db.Speaker
import io.github.first_uninteresting_username.purple.core.data.db.ToolCallStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Writes one session's history in order on a single queue (PLAN.md "History"): the conversation
 * row is created with the first thing worth keeping, so sessions that never connected leave
 * nothing behind. Turns are finished caption lines; sources are deduplicated by URL. The
 * conversation title is the first thing the user said (≤60 characters). A continued conversation
 * ([continuing]) appends to its existing row and keeps its title.
 */
class ConversationRecorder(
    scope: CoroutineScope,
    private val store: HistoryStore,
    private val model: String,
    private val now: () -> Long = System::currentTimeMillis,
    continuing: Long? = null,
    knownSources: Set<String> = emptySet(),
) {
    private val ops = Channel<suspend (Long) -> Unit>(Channel.UNLIMITED)
    private val idSignal = CompletableDeferred<Long?>()
    private var conversationId: Long? = continuing
    private var title: String? = null
    private val sources = knownSources.toMutableSet()
    private var ended = false
    private var sentAny = false

    /** The conversation's id once something was recorded (for cost rows); null before. */
    val id: Long? get() = conversationId

    init {
        continuing?.let(idSignal::complete)
        scope.launch {
            for (op in ops) {
                val id = conversationId ?: runCatching { store.startConversation(model, now()) }.getOrNull()?.also {
                    conversationId = it
                    idSignal.complete(it)
                } ?: continue
                runCatching { op(id) }
            }
        }
    }

    /** Suspends until the conversation row exists (or returns null if nothing was recorded). */
    suspend fun awaitId(): Long? = if (ended && conversationId == null) null else idSignal.await()

    fun turn(fromUser: Boolean, text: String) {
        val t = text.trim()
        if (t.isEmpty() || ended) return
        if (fromUser && title == null) title = if (t.length <= 60) t else t.take(59).trimEnd() + "…"
        val at = now()
        send { id -> store.addTurn(id, if (fromUser) Speaker.USER else Speaker.MODEL, t, at) }
    }

    fun source(url: String, title: String?, kind: SourceKind = SourceKind.EXA) {
        if (ended || !sources.add(url)) return
        val at = now()
        send { id -> store.addSource(id, url, title, kind, at) }
    }

    fun toolStarted(callId: String, name: String, argsJson: String) {
        if (ended) return
        val at = now()
        send { id -> store.toolStarted(id, callId, name, argsJson, at) }
    }

    fun toolFinished(callId: String, status: ToolCallStatus, resultJson: String?) {
        if (ended) return
        val at = now()
        send { id -> store.toolFinished(id, callId, status, resultJson, at) }
    }

    /** Closes the conversation; only if something was recorded. */
    fun end() {
        if (ended) return
        ended = true
        val at = now()
        val t = title
        if (!sentAny) {
            idSignal.complete(null)
            ops.close()
            return
        }
        ops.trySend { id -> store.endConversation(id, at, t) }
        ops.close()
    }

    private fun send(op: suspend (Long) -> Unit) {
        sentAny = true
        ops.trySend(op)
    }
}
