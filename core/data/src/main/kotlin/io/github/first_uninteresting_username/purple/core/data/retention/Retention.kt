package io.github.first_uninteresting_username.purple.core.data.retention

import io.github.first_uninteresting_username.purple.core.data.db.ConversationDao
import java.time.Clock
import java.time.Duration

/** History retention (PLAN.md: default 90 days; 7 days – forever). */
enum class Retention(val days: Long?) {
    Days7(7), Days30(30), Days90(90), Year(365), Forever(null);

    companion object {
        val Default = Days90
    }
}

/**
 * Deletes conversations (and, by cascade, their turns, sources and tool calls) older than the
 * retention window, then the thumbnail files they referenced. Usage rows stay (with a null
 * conversation) so monthly cost totals remain correct.
 */
class RetentionCleaner(
    private val conversations: ConversationDao,
    private val clock: Clock,
    private val deleteFile: (String) -> Unit,
) {
    suspend fun clean(retention: Retention): Int {
        val days = retention.days ?: return 0
        val cutoff = clock.instant().minus(Duration.ofDays(days)).toEpochMilli()
        val files = conversations.thumbnailsOlderThan(cutoff)
        val n = conversations.deleteOlderThan(cutoff)
        files.forEach { runCatching { deleteFile(it) } }
        return n
    }

    suspend fun deleteAll(): Int {
        val files = conversations.allThumbnails()
        val n = conversations.deleteAll()
        files.forEach { runCatching { deleteFile(it) } }
        return n
    }
}
