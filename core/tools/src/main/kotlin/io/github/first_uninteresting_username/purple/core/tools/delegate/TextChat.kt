package io.github.first_uninteresting_username.purple.core.tools.delegate

import io.github.first_uninteresting_username.purple.core.tools.ToolCall
import io.github.first_uninteresting_username.purple.core.tools.ToolResponse
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import kotlin.coroutines.cancellation.CancellationException
import okhttp3.OkHttpClient

/** A finished line of the conversation so far (the sheet's transcript). */
data class ChatTurn(val fromUser: Boolean, val text: String)

/** A typed conversation: one message in, the model's reply out. */
interface TextConversation {
    suspend fun send(text: String): String
}

/**
 * Text mode on the sub-agent's model (PLAN.md "Modes", user 2026-12-12): with Settings → Sub-agent
 * set, typed messages go to that model instead of Live. One [AgentChat] per stretch of text mode,
 * seeded with the transcript so far; each [send] runs the model's tool calls through [run] (the
 * session's dispatcher: lock rules, confirmations, presence, history) until it answers in text.
 *
 * [system] and [tools] are fixed for the chat's lifetime and the history only grows, so every
 * request starts with the previous one: the provider's prompt cache covers all but the newest turn.
 */
class TextChat(
    endpoint: AgentEndpoint,
    http: OkHttpClient,
    system: String,
    private val tools: List<ToolSpec>,
    prior: List<ChatTurn>,
    private val run: suspend (ToolCall) -> ToolResponse,
    cacheKey: String? = null,
    private val maxSteps: Int = 30,
    private val onUsage: (AgentUsage) -> Unit = {},
) : TextConversation {
    private val chat = AgentChat.create(endpoint, http, system, tools, cacheKey)
    private val allowed = tools.map { it.name }.toSet()

    /** Seed turns not sent yet: they go out with the first message, merged so roles alternate. */
    private var seed: List<ChatTurn>? = prior.filter { it.text.isNotBlank() }

    /**
     * Sends [text] and returns the model's reply. If the turn fails halfway, the history is put
     * back as it was before [text] (so no tool call is left without a result) and the failure is
     * recorded as the reply, then rethrown.
     */
    override suspend fun send(text: String): String {
        val mark = chat.mark()
        val turns = seed.orEmpty() + ChatTurn(true, text)
        seed = null
        val merged = merge(turns)
        // Providers want the user first.
        if (!merged.first().fromUser) chat.addUser("(Earlier in this conversation, by voice.)")
        merged.forEach { if (it.fromUser) chat.addUser(it.text) else chat.addAssistant(it.text) }
        val reply = StringBuilder()
        try {
            var steps = 0
            while (true) {
                if (steps++ >= maxSteps) throw AgentApiException("The text model used $maxSteps steps without answering.")
                val turn = chat.step()
                turn.usage?.let(onUsage)
                turn.text?.takeIf { it.isNotBlank() }?.let { if (reply.isNotEmpty()) reply.append("\n\n"); reply.append(it.trim()) }
                if (turn.calls.isEmpty()) return reply.toString().ifBlank { "(No answer.)" }
                chat.addResults(
                    turn.calls.map { c ->
                        if (c.name !in allowed) {
                            AgentToolOutput(c.id, c.name, """{"error":"No tool '${c.name}' here."}""")
                        } else {
                            val res = run(ToolCall(c.id, c.name, c.args))
                            AgentToolOutput(c.id, c.name, res.response.toString().take(MAX_RESULT_CHARS), res.image)
                        }
                    },
                )
            }
        } catch (e: Exception) {
            chat.rollback(mark)
            merged.forEach { if (it.fromUser) chat.addUser(it.text) else chat.addAssistant(it.text) }
            if (e !is CancellationException) chat.addAssistant("(No reply: ${e.message ?: e::class.simpleName}.)")
            else chat.addAssistant("(The user stopped this reply.)")
            throw e
        }
    }

    private companion object {
        const val MAX_RESULT_CHARS = 60_000

        /** Consecutive lines from one side become one message. */
        fun merge(turns: List<ChatTurn>): List<ChatTurn> = turns.fold(mutableListOf()) { acc, t ->
            val last = acc.lastOrNull()
            if (last != null && last.fromUser == t.fromUser) acc[acc.lastIndex] = last.copy(text = last.text + "\n\n" + t.text) else acc += t
            acc
        }
    }
}
