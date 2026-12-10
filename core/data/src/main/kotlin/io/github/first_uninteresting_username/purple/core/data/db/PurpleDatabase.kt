package io.github.first_uninteresting_username.purple.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [ConversationEntity::class, TurnEntity::class, TurnFts::class, SourceEntity::class, ToolCallEntity::class, UsageEntity::class, MemoryEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class PurpleDatabase : RoomDatabase() {
    abstract fun conversations(): ConversationDao
    abstract fun usage(): UsageDao
    abstract fun memories(): MemoryDao

    companion object {
        fun create(context: Context): PurpleDatabase =
            Room.databaseBuilder(context, PurpleDatabase::class.java, "purple.db").build()
    }
}
