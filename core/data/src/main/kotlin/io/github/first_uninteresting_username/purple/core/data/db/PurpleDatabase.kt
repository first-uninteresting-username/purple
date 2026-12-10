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

        /** v2 drops a per-conversation flag of a removed feature (PLAN.md "Search tools"). */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversations DROP COLUMN usedGoogleGrounding")
            }
        }
    }
}
