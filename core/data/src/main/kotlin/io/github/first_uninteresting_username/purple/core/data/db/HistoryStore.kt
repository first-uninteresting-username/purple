package io.github.first_uninteresting_username.purple.core.data.db

data class PriorTurn(val fromUser: Boolean, val text: String)

/** What a continued conversation starts from: its transcript and the sources it already has. */
data class PriorConversation(val turns: List<PriorTurn>, val sourceUrls: Set<String>)

/** Writes one conversation's history (PLAN.md "History"): text only, no audio. */
interface HistoryStore {
    suspend fun startConversation(model: String, at: Long): Long
    suspend fun addTurn(conversationId: Long, speaker: Speaker, text: String, at: Long)
    suspend fun addSource(conversationId: Long, url: String, title: String?, kind: SourceKind, at: Long)
    suspend fun toolStarted(conversationId: Long, callId: String, name: String, argsJson: String, at: Long)
    suspend fun toolFinished(conversationId: Long, callId: String, status: ToolCallStatus, resultJson: String?, at: Long)
    suspend fun endConversation(conversationId: Long, at: Long, title: String?)
    /** An earlier conversation to continue; null if it no longer exists. */
    suspend fun prior(conversationId: Long): PriorConversation?
}

class RoomHistoryStore(private val dao: ConversationDao) : HistoryStore {
    override suspend fun startConversation(model: String, at: Long) = dao.insert(ConversationEntity(startedAt = at, model = model))

    override suspend fun addTurn(conversationId: Long, speaker: Speaker, text: String, at: Long) {
        dao.insertTurn(TurnEntity(conversationId = conversationId, speaker = speaker, text = text, at = at))
    }

    override suspend fun addSource(conversationId: Long, url: String, title: String?, kind: SourceKind, at: Long) {
        dao.insertSource(SourceEntity(conversationId = conversationId, url = url, title = title, kind = kind, at = at))
    }

    override suspend fun toolStarted(conversationId: Long, callId: String, name: String, argsJson: String, at: Long) {
        dao.insertToolCall(ToolCallEntity(conversationId = conversationId, callId = callId, name = name, argsJson = argsJson, startedAt = at))
    }

    override suspend fun toolFinished(conversationId: Long, callId: String, status: ToolCallStatus, resultJson: String?, at: Long) =
        dao.finishToolCall(conversationId, callId, status, resultJson, at)

    override suspend fun endConversation(conversationId: Long, at: Long, title: String?) {
        val c = dao.get(conversationId) ?: return
        dao.update(c.copy(endedAt = at, title = c.title ?: title))
    }

    override suspend fun prior(conversationId: Long): PriorConversation? {
        dao.get(conversationId) ?: return null
        return PriorConversation(
            turns = dao.turns(conversationId).map { PriorTurn(it.speaker == Speaker.USER, it.text) },
            sourceUrls = dao.sources(conversationId).map { it.url }.toSet(),
        )
    }
}
