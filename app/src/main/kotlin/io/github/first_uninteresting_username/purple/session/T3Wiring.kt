package io.github.first_uninteresting_username.purple.session

import io.github.first_uninteresting_username.purple.core.t3.T3Credentials
import io.github.first_uninteresting_username.purple.core.t3.T3Exception
import io.github.first_uninteresting_username.purple.core.t3.T3Failure
import io.github.first_uninteresting_username.purple.core.t3.T3HttpClient
import io.github.first_uninteresting_username.purple.core.t3.T3Live
import io.github.first_uninteresting_username.purple.core.t3.T3Orchestration
import io.github.first_uninteresting_username.purple.core.t3.T3RpcClient
import io.github.first_uninteresting_username.purple.core.t3.T3Shell
import io.github.first_uninteresting_username.purple.core.t3.ThreadDefaults
import io.github.first_uninteresting_username.purple.core.t3.ThreadNotice
import io.github.first_uninteresting_username.purple.core.tools.t3.T3Access
import io.github.first_uninteresting_username.purple.core.tools.t3.T3Tools
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient

/**
 * Connects the T3 Code tools to the paired server for one Purple session: reads come from the live
 * shell (falling back to REST), sends/launches go over the `/ws` link, and [ThreadNotice]s for
 * threads the user asked about are announced in the session (D2e). [close] when the session ends.
 */
class T3Wiring(
    private val scope: CoroutineScope,
    http: OkHttpClient,
    private val creds: T3Credentials,
    private val controller: () -> SessionController,
) : T3Access {
    private val rest = T3HttpClient(http)
    private val rpc = T3RpcClient(http)
    private val live = T3Live(scope, connect = { T3Orchestration(rpc.connect(creds)) })
    private var noticeJob: Job? = null

    val tools = T3Tools(this, onReply = { title, text -> controller().showCard(title, text) })

    override suspend fun shell(): T3Shell {
        live.start()
        ensureNotices()
        return withTimeoutOrNull(5.seconds) { live.currentShell() } ?: rest.shell(creds)
    }

    override suspend fun transcript(threadId: String): JsonObject = rest.transcript(creds, threadId)

    override suspend fun launchThread(projectId: String, title: String, text: String, defaults: ThreadDefaults): String =
        link().launchThread(projectId, title, text, defaults)

    override suspend fun sendMessage(threadId: String, text: String) = link().sendMessage(threadId, text)

    override suspend fun dispatch(command: JsonObject) = link().dispatch(command)

    override suspend fun serverConfig(): JsonObject =
        link().call("server.getConfig", JsonObject(emptyMap())) as? JsonObject ?: JsonObject(emptyMap())

    override fun watch(threadId: String) {
        live.watch(threadId)
        live.start()
        ensureNotices()
    }

    fun close() {
        noticeJob?.cancel()
        live.stop()
    }

    private suspend fun link() = withTimeoutOrNull(10.seconds) { live.link() }
        ?: throw T3Exception(T3Failure.Network, "Couldn't connect to T3 Code")

    @Synchronized
    private fun ensureNotices() {
        if (noticeJob?.isActive == true) return
        noticeJob = scope.launch {
            live.notices.collect { n -> controller().announce(SessionMessages.t3Notice(n), modelNote(n)) }
        }
    }

    companion object {
        /** What the model is told, so it says it briefly in its own words. */
        fun modelNote(n: ThreadNotice): String {
            val what = when (n) {
                is ThreadNotice.Finished -> "has finished"
                is ThreadNotice.Stopped -> "stopped (${T3Tools.spoken(n.thread)})"
                is ThreadNotice.NeedsAnswer -> "is waiting for the user's answer (read it with t3_read_thread, answer with t3_answer)"
            }
            return "[Purple system note, not from the user] The T3 Code thread “${n.thread.title}” $what. " +
                "Tell the user in one short sentence; offer to read the reply if it finished."
        }
    }
}
