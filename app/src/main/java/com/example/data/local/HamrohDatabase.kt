package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface CommandLogDao {
    @Query("SELECT * FROM command_logs ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<CommandLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: CommandLogEntity): Long

    @Query("DELETE FROM command_logs")
    suspend fun clearAll()
}

@Dao
interface AssistantMessageDao {
    @Query("SELECT * FROM assistant_messages ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<AssistantMessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(message: AssistantMessageEntity): Long

    @Query("DELETE FROM assistant_messages")
    suspend fun clearAll()
}

@Dao
interface TelegramContactCacheDao {
    @Query("SELECT * FROM telegram_contacts_cache ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<TelegramContactCacheEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(contacts: List<TelegramContactCacheEntity>)

    @Query("DELETE FROM telegram_contacts_cache")
    suspend fun clearAll()
}

@Database(
    entities = [
        CommandLogEntity::class,
        AssistantMessageEntity::class,
        TelegramContactCacheEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class HamrohDatabase : RoomDatabase() {
    abstract fun commandLogDao(): CommandLogDao
    abstract fun assistantMessageDao(): AssistantMessageDao
    abstract fun telegramContactCacheDao(): TelegramContactCacheDao

    companion object {
        @Volatile
        private var instance: HamrohDatabase? = null

        fun getInstance(context: Context): HamrohDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    HamrohDatabase::class.java,
                    "hamroh_ai.db"
                ).build().also { instance = it }
            }
        }
    }
}
