package com.radionanny.zametki.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "notes")
data class Note(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val body: String,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(tableName = "recordings")
data class RecordingEntity(
    @PrimaryKey val id: String,
    val createdAt: Long,
    val durationMs: Long,
    val sizeBytes: Long,
    val fileName: String
)

/** История подключений, ошибок и отключений. */
@Entity(tableName = "events")
data class EventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: Long,
    val kind: String,
    val text: String
)

@Dao
interface NoteDao {
    @Query(
        "SELECT * FROM notes WHERE title LIKE '%' || :q || '%' COLLATE NOCASE OR body LIKE '%' || :q || '%' COLLATE NOCASE ORDER BY updatedAt DESC"
    )
    fun search(q: String): Flow<List<Note>>

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun get(id: Long): Note?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(note: Note): Long

    @Update
    suspend fun update(note: Note)

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface RecordingDao {
    @Query("SELECT * FROM recordings ORDER BY createdAt DESC")
    fun all(): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recordings WHERE id = :id")
    suspend fun get(id: String): RecordingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(r: RecordingEntity)

    @Query("DELETE FROM recordings WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM recordings WHERE createdAt < :before")
    suspend fun olderThan(before: Long): List<RecordingEntity>
}

@Dao
interface EventDao {
    @Query("SELECT * FROM events ORDER BY ts DESC LIMIT 200")
    fun recent(): Flow<List<EventEntity>>

    @Insert
    suspend fun insert(e: EventEntity)

    @Query("DELETE FROM events WHERE id NOT IN (SELECT id FROM events ORDER BY ts DESC LIMIT 500)")
    suspend fun trim()

    @Query("DELETE FROM events")
    suspend fun clear()
}

@Database(entities = [Note::class, RecordingEntity::class, EventEntity::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun notes(): NoteDao
    abstract fun recordings(): RecordingDao
    abstract fun events(): EventDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "zametki.db").build()
    }
}
