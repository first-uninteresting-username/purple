package io.github.first_uninteresting_username.purple.core.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.data.db.ConversationEntity
import io.github.first_uninteresting_username.purple.core.data.db.PurpleDatabase
import io.github.first_uninteresting_username.purple.core.data.db.Speaker
import io.github.first_uninteresting_username.purple.core.data.db.TurnEntity
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun `v1 database keeps its history when upgraded to v2`() = runTest {
        val name = "migration-test.db"
        context.deleteDatabase(name)
        // Build the current schema, then turn it back into v1: an extra flag column on conversations
        // (the migration keeps only the v2 columns, so the name doesn't matter) and user_version 1.
        var id = 0L
        Room.databaseBuilder(context, PurpleDatabase::class.java, name).allowMainThreadQueries().build().apply {
            id = conversations().insert(ConversationEntity(startedAt = 1, title = "Weather", model = "gemini-4-live"))
            conversations().insertTurn(TurnEntity(conversationId = id, speaker = Speaker.USER, text = "Will it rain?", at = 2))
            close()
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).apply {
            execSQL("ALTER TABLE conversations ADD COLUMN oldFlag INTEGER NOT NULL DEFAULT 0")
            version = 1
            close()
        }

        val db = Room.databaseBuilder(context, PurpleDatabase::class.java, name)
            .addMigrations(PurpleDatabase.MIGRATION_1_2).allowMainThreadQueries().build()
        val columns = db.openHelper.readableDatabase.query("PRAGMA table_info(conversations)").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) }
        }
        assertThat(columns).containsExactly("id", "startedAt", "endedAt", "title", "model")
        assertThat(db.conversations().get(id)?.title).isEqualTo("Weather")
        assertThat(db.conversations().turns(id).map { it.text }).containsExactly("Will it rain?")
        // Ids keep counting up after the table swap.
        assertThat(db.conversations().insert(ConversationEntity(startedAt = 3, model = "m"))).isGreaterThan(id)
        db.close()
    }
}
