package de.boxtimer.training

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert

@Entity(tableName = "profiles")
data class ProfileRow(@PrimaryKey val id: String, val payload: String)

@Entity(tableName = "history")
data class HistoryRow(@PrimaryKey val id: String, val started: Long, val payload: String)

@Entity(tableName = "checkpoint")
data class CheckpointRow(@PrimaryKey val id: Int = 1, val payload: String)

@Dao
interface TrainingDao {
    @Query("SELECT payload FROM profiles ORDER BY rowid")
    fun profiles(): List<String>

    @Upsert
    fun save(row: ProfileRow)

    @Query("DELETE FROM profiles WHERE id = :id")
    fun delete(id: String)

    @Query("SELECT payload FROM history ORDER BY started DESC")
    fun history(): List<String>

    @Query("DELETE FROM history")
    fun clearHistory()

    @Upsert
    fun record(row: HistoryRow)

    @Query("DELETE FROM history WHERE id NOT IN (SELECT id FROM history ORDER BY started DESC LIMIT 100)")
    fun trimHistory()

    @Upsert
    fun checkpoint(row: CheckpointRow)

    @Query("SELECT payload FROM checkpoint WHERE id = 1")
    fun recover(): String?

    @Query("DELETE FROM checkpoint")
    fun clearCheckpoint()
}

@Database(entities = [ProfileRow::class, HistoryRow::class, CheckpointRow::class], version = 1)
abstract class TrainingDatabase : RoomDatabase() {
    abstract fun training(): TrainingDao
}
