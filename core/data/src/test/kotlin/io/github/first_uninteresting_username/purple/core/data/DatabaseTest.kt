package io.github.first_uninteresting_username.purple.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.data.db.ConversationEntity
import io.github.first_uninteresting_username.purple.core.data.db.CostProvider
import io.github.first_uninteresting_username.purple.core.data.db.MemoryEntity
import io.github.first_uninteresting_username.purple.core.data.db.PurpleDatabase
import io.github.first_uninteresting_username.purple.core.data.db.SourceEntity
import io.github.first_uninteresting_username.purple.core.data.db.SourceKind
import io.github.first_uninteresting_username.purple.core.data.db.Speaker
import io.github.first_uninteresting_username.purple.core.data.db.ToolCallEntity
import io.github.first_uninteresting_username.purple.core.data.db.ToolCallStatus
import io.github.first_uninteresting_username.purple.core.data.db.TurnEntity
import io.github.first_uninteresting_username.purple.core.data.db.UsageEntity
import io.github.first_uninteresting_username.purple.core.data.retention.Retention
import io.github.first_uninteresting_username.purple.core.data.retention.RetentionCleaner
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DatabaseTest {
    private lateinit var db: PurpleDatabase
    private val day = TimeUnit.DAYS.toMillis(1)
    private val now = Instant.parse("2026-12-10T12:00:00Z")

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), PurpleDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun tearDown() = db.close()

    private suspend fun conversation(daysAgo: Long, vararg lines: Pair<Speaker, String>, thumb: String? = null): Long {
        val at = now.toEpochMilli() - daysAgo * day
        val id = db.conversations().insert(ConversationEntity(startedAt = at, model = "gemini-4-live"))
        lines.forEachIndexed { i, (who, text) ->
            db.conversations().insertTurn(TurnEntity(conversationId = id, speaker = who, text = text, at = at + i, thumbnailPath = if (i == 0) thumb else null))
        }
        return id
    }

    @Test fun `turns sources and tool calls round-trip in order`() = runTest {
        val id = conversation(0, Speaker.USER to "weather in Warsaw?", Speaker.MODEL to "Sunny and three degrees.")
        db.conversations().insertSource(SourceEntity(conversationId = id, url = "https://a.example", title = "A", kind = SourceKind.EXA, at = 1))
        db.conversations().insertToolCall(ToolCallEntity(conversationId = id, callId = "c1", name = "quick_search", argsJson = "{}", startedAt = 1))
        db.conversations().finishToolCall(id, "c1", ToolCallStatus.OK, "{\"ok\":true}", 2)
        assertThat(db.conversations().turns(id).map { it.speaker }).containsExactly(Speaker.USER, Speaker.MODEL).inOrder()
        assertThat(db.conversations().sources(id).single().kind).isEqualTo(SourceKind.EXA)
        val call = db.conversations().toolCalls(id).single()
        assertThat(call.status).isEqualTo(ToolCallStatus.OK)
        assertThat(call.finishedAt).isEqualTo(2)
    }

    @Test fun `full text search finds conversations by transcript words`() = runTest {
        val a = conversation(1, Speaker.USER to "how tall is the Eiffel tower")
        conversation(0, Speaker.USER to "set a timer for pasta")
        val b = conversation(2, Speaker.MODEL to "The tower in Pisa leans")
        assertThat(db.conversations().search("tower").map { it.id }).containsExactly(a, b).inOrder()
        assertThat(db.conversations().search("pasta")).hasSize(1)
        assertThat(db.conversations().search("nothing")).isEmpty()
    }

    @Test fun `retention deletes old conversations with their rows and thumbnails, keeps usage`() = runTest {
        val old = conversation(100, Speaker.USER to "old", thumb = "/files/old.webp")
        val recent = conversation(10, Speaker.USER to "recent", thumb = "/files/new.webp")
        db.usage().insert(UsageEntity(conversationId = old, provider = CostProvider.EXA, kind = "lite", costUsd = 0.004, at = 0))
        val deleted = mutableListOf<String>()
        val cleaner = RetentionCleaner(db.conversations(), Clock.fixed(now, ZoneOffset.UTC)) { deleted += it }
        assertThat(cleaner.clean(Retention.Days90)).isEqualTo(1)
        assertThat(db.conversations().get(old)).isNull()
        assertThat(db.conversations().turns(old)).isEmpty()
        assertThat(db.conversations().get(recent)).isNotNull()
        assertThat(deleted).containsExactly("/files/old.webp")
        // usage row survives with a null conversation, so the month total is unchanged
        assertThat(db.usage().totalBetween(0, Long.MAX_VALUE)).isWithin(1e-9).of(0.004)
        // search index follows deletions
        assertThat(db.conversations().search("old")).isEmpty()
    }

    @Test fun `a continued conversation counts from its last activity for retention and order`() = runTest {
        val continued = conversation(100, Speaker.USER to "trip plans")
        db.conversations().end(continued, now.toEpochMilli() - day)
        val other = conversation(5, Speaker.USER to "timer")
        val cleaner = RetentionCleaner(db.conversations(), Clock.fixed(now, ZoneOffset.UTC)) { }
        assertThat(cleaner.clean(Retention.Days90)).isEqualTo(0)
        assertThat(db.conversations().observeAll().first().map { it.id }).containsExactly(continued, other).inOrder()
        assertThat(db.conversations().search("trip").single().id).isEqualTo(continued)
    }

    @Test fun `forever retention deletes nothing, delete all deletes everything`() = runTest {
        conversation(1000, Speaker.USER to "ancient", thumb = "/t.webp")
        val deleted = mutableListOf<String>()
        val cleaner = RetentionCleaner(db.conversations(), Clock.fixed(now, ZoneOffset.UTC)) { deleted += it }
        assertThat(cleaner.clean(Retention.Forever)).isEqualTo(0)
        assertThat(cleaner.deleteAll()).isEqualTo(1)
        assertThat(deleted).containsExactly("/t.webp")
    }

    @Test fun `usage sums per provider`() = runTest {
        val id = conversation(0, Speaker.USER to "x")
        db.usage().insert(UsageEntity(conversationId = id, provider = CostProvider.GEMINI, kind = "turn", costUsd = 0.01, at = 1))
        db.usage().insert(UsageEntity(conversationId = id, provider = CostProvider.GEMINI, kind = "turn", costUsd = 0.02, at = 2))
        db.usage().insert(UsageEntity(conversationId = id, provider = CostProvider.EXA, kind = "lite", costUsd = 0.004, at = 3))
        val byProvider = db.usage().costByProvider(id).associate { it.provider to it.usd }
        assertThat(byProvider[CostProvider.GEMINI]).isWithin(1e-9).of(0.03)
        assertThat(byProvider[CostProvider.EXA]).isWithin(1e-9).of(0.004)
        assertThat(db.usage().totalBetween(2, 3)).isWithin(1e-9).of(0.02)
    }

    @Test fun `memories crud`() = runTest {
        val id = db.memories().insert(MemoryEntity(text = "My sister is called Ana", createdAt = 1, updatedAt = 1))
        db.memories().insert(MemoryEntity(text = "I am vegetarian", createdAt = 2, updatedAt = 2))
        assertThat(db.memories().find("sister").single().id).isEqualTo(id)
        db.memories().update(MemoryEntity(id = id, text = "My sister is called Anna", createdAt = 1, updatedAt = 3))
        assertThat(db.memories().all().first().text).isEqualTo("My sister is called Anna")
        assertThat(db.memories().delete(id)).isEqualTo(1)
        assertThat(db.memories().all().map { it.text }).containsExactly("I am vegetarian")
    }
}
