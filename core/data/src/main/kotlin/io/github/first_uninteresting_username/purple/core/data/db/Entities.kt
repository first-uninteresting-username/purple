package io.github.first_uninteresting_username.purple.core.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "conversations", indices = [Index("startedAt")])
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val endedAt: Long? = null,
    val title: String? = null,
    val model: String,
    /** Grounded results may only be stored in the user's own history (Gemini API terms). */
    val usedGoogleGrounding: Boolean = false,
)

enum class Speaker { USER, MODEL }

@Entity(
    tableName = "turns",
    foreignKeys = [ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("conversationId")],
)
data class TurnEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val speaker: Speaker,
    val text: String,
    val at: Long,
    /** App-private file path of a screenshot thumbnail, if one was shared on this turn. */
    val thumbnailPath: String? = null,
)

@Fts4(contentEntity = TurnEntity::class)
@Entity(tableName = "turns_fts")
data class TurnFts(val text: String)

enum class SourceKind { EXA, GOOGLE }

@Entity(
    tableName = "sources",
    foreignKeys = [ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("conversationId")],
)
data class SourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val url: String,
    val title: String?,
    val kind: SourceKind,
    val at: Long,
)

enum class ToolCallStatus { RUNNING, OK, ERROR, DECLINED, CANCELLED }

@Entity(
    tableName = "tool_calls",
    foreignKeys = [ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("conversationId"), Index(value = ["conversationId", "callId"], unique = true)],
)
data class ToolCallEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: Long,
    val callId: String,
    val name: String,
    val argsJson: String,
    val resultJson: String? = null,
    val status: ToolCallStatus = ToolCallStatus.RUNNING,
    val startedAt: Long,
    val finishedAt: Long? = null,
)

enum class CostProvider { GEMINI, EXA }

/** One billed unit: a Gemini usageMetadata message or an Exa call. */
@Entity(
    tableName = "usage",
    foreignKeys = [ForeignKey(entity = ConversationEntity::class, parentColumns = ["id"], childColumns = ["conversationId"], onDelete = ForeignKey.SET_NULL)],
    indices = [Index("conversationId"), Index("at")],
)
data class UsageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Null once the conversation is deleted: monthly totals survive history cleanup. */
    val conversationId: Long?,
    val provider: CostProvider,
    /** e.g. "turn" for Gemini, "lite"/"auto"/"contents"/"agent" for Exa. */
    val kind: String,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val costUsd: Double,
    val at: Long,
)

@Entity(tableName = "memories")
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val createdAt: Long,
    val updatedAt: Long,
)
