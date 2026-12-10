package io.github.first_uninteresting_username.purple.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ConversationEntity::class, TurnEntity::class, TurnFts::class, SourceEntity::class, ToolCallEntity::class, UsageEntity::class, MemoryEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class PurpleDatabase : RoomDatabase() {
    abstract fun conversations(): ConversationDao
    abstract fun usage(): UsageDao
    abstract fun memories(): MemoryDao

    companion object {
        fun create(context: Context): PurpleDatabase =
            Room.databaseBuilder(context, PurpleDatabase::class.java, "purple.db").addMigrations(MIGRATION_1_2).build()

        /**
         * v2 drops a per-conversation flag of a removed feature (PLAN.md "Search tools"). Rebuilt
         * the way Room's own migrations do (copy the kept columns, swap tables) rather than with
         * `DROP COLUMN`, which needs SQLite 3.35 (Robolectric's is older). Foreign keys are off
         * during migrations (Room turns them on in onOpen), so turns/sources/tool calls stay.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `_new_conversations` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`startedAt` INTEGER NOT NULL, `endedAt` INTEGER, `title` TEXT, `model` TEXT NOT NULL)",
                )
                db.execSQL("INSERT INTO `_new_conversations` (`id`, `startedAt`, `endedAt`, `title`, `model`) SELECT `id`, `startedAt`, `endedAt`, `title`, `model` FROM `conversations`")
                db.execSQL("DROP TABLE `conversations`")
                db.execSQL("ALTER TABLE `_new_conversations` RENAME TO `conversations`")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_conversations_startedAt` ON `conversations` (`startedAt`)")
            }
        }
    }
}
