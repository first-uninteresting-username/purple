package io.github.first_uninteresting_username.purple.core.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Insert suspend fun insert(c: ConversationEntity): Long
    @Update suspend fun update(c: ConversationEntity)
    @Query("SELECT * FROM conversations WHERE id = :id") suspend fun get(id: Long): ConversationEntity?
    @Query("SELECT * FROM conversations ORDER BY COALESCE(endedAt, startedAt) DESC") fun observeAll(): Flow<List<ConversationEntity>>
    @Query("UPDATE conversations SET endedAt = :at WHERE id = :id") suspend fun end(id: Long, at: Long)

    @Insert suspend fun insertTurn(t: TurnEntity): Long
    @Query("SELECT * FROM turns WHERE conversationId = :conversationId ORDER BY at, id") suspend fun turns(conversationId: Long): List<TurnEntity>

    @Insert suspend fun insertSource(s: SourceEntity): Long
    @Query("SELECT * FROM sources WHERE conversationId = :conversationId ORDER BY at, id") suspend fun sources(conversationId: Long): List<SourceEntity>

    @Insert suspend fun insertToolCall(t: ToolCallEntity): Long
    @Query("UPDATE tool_calls SET status = :status, resultJson = :resultJson, finishedAt = :at WHERE conversationId = :conversationId AND callId = :callId")
    suspend fun finishToolCall(conversationId: Long, callId: String, status: ToolCallStatus, resultJson: String?, at: Long)
    @Query("SELECT * FROM tool_calls WHERE conversationId = :conversationId ORDER BY startedAt, id") suspend fun toolCalls(conversationId: Long): List<ToolCallEntity>

    /** Full-text search over transcripts; most recently active conversations first. [query] is FTS4 MATCH syntax. */
    @Query(
        """SELECT DISTINCT c.* FROM conversations c JOIN turns t ON t.conversationId = c.id
           JOIN turns_fts ON turns_fts.rowid = t.id WHERE turns_fts MATCH :query ORDER BY COALESCE(c.endedAt, c.startedAt) DESC""",
    )
    suspend fun search(query: String): List<ConversationEntity>

    @Query("SELECT thumbnailPath FROM turns WHERE thumbnailPath IS NOT NULL AND conversationId IN (SELECT id FROM conversations WHERE COALESCE(endedAt, startedAt) < :cutoff)")
    suspend fun thumbnailsOlderThan(cutoff: Long): List<String>
    @Query("DELETE FROM conversations WHERE COALESCE(endedAt, startedAt) < :cutoff") suspend fun deleteOlderThan(cutoff: Long): Int

    @Query("SELECT thumbnailPath FROM turns WHERE thumbnailPath IS NOT NULL") suspend fun allThumbnails(): List<String>
    @Query("DELETE FROM conversations") suspend fun deleteAll(): Int
    @Query("DELETE FROM conversations WHERE id = :id") suspend fun delete(id: Long)
}

data class ProviderCost(val provider: CostProvider, val usd: Double)

@Dao
interface UsageDao {
    @Insert suspend fun insert(u: UsageEntity): Long
    @Query("SELECT provider, SUM(costUsd) AS usd FROM usage WHERE conversationId = :conversationId GROUP BY provider")
    suspend fun costByProvider(conversationId: Long): List<ProviderCost>
    @Query("SELECT COALESCE(SUM(costUsd), 0) FROM usage WHERE at >= :from AND at < :until")
    suspend fun totalBetween(from: Long, until: Long): Double
    @Query("SELECT COALESCE(SUM(costUsd), 0) FROM usage WHERE at >= :from AND at < :until")
    fun observeTotalBetween(from: Long, until: Long): Flow<Double>
}

@Dao
interface MemoryDao {
    @Insert suspend fun insert(m: MemoryEntity): Long
    @Update suspend fun update(m: MemoryEntity)
    @Query("DELETE FROM memories WHERE id = :id") suspend fun delete(id: Long): Int
    @Query("SELECT * FROM memories ORDER BY createdAt") suspend fun all(): List<MemoryEntity>
    @Query("SELECT * FROM memories ORDER BY createdAt") fun observeAll(): Flow<List<MemoryEntity>>
    @Query("SELECT * FROM memories WHERE text LIKE '%' || :fragment || '%' ORDER BY createdAt") suspend fun find(fragment: String): List<MemoryEntity>
}
