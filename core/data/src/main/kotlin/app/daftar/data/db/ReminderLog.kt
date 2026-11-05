package app.daftar.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * One reminder that was posted (or skipped) — INV-27: the unique key means a reminder is sent at
 * most once per (target, due_revision, offset), whichever worker or screen gets there first.
 */
@Entity(
    tableName = "reminder_log",
    indices = [Index(value = ["target_type", "target_id", "due_revision", "offset_days"], unique = true)],
)
data class ReminderLogEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "target_type") val targetType: String,
    @ColumnInfo(name = "target_id") val targetId: String,
    @ColumnInfo(name = "due_revision") val dueRevision: Int,
    @ColumnInfo(name = "offset_days") val offsetDays: Int,
    @ColumnInfo(name = "fire_date") val fireDate: String,
    @ColumnInfo(name = "posted_at") val postedAt: Long?,
    @ColumnInfo(name = "cancelled_at") val cancelledAt: Long?,
)

@Dao
interface ReminderLogDao {
    /** Returns -1 when the key already exists (another run handled it). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entry: ReminderLogEntity): Long

    @Query("SELECT * FROM reminder_log")
    suspend fun all(): List<ReminderLogEntity>

    /** Posted notifications that may still be on screen. */
    @Query("SELECT * FROM reminder_log WHERE posted_at IS NOT NULL AND cancelled_at IS NULL")
    suspend fun shown(): List<ReminderLogEntity>

    @Query("UPDATE reminder_log SET cancelled_at = :at WHERE id = :id AND cancelled_at IS NULL")
    suspend fun markCancelled(id: String, at: Long): Int
}
