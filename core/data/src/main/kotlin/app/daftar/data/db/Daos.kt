package app.daftar.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface OperationLogDao {
    /** Returns -1 when the key already exists (idempotent retry). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entry: OperationLogEntity): Long

    @Query("SELECT * FROM operation_log WHERE operation_key = :key")
    suspend fun find(key: String): OperationLogEntity?
}

@Dao
interface AuditEventDao {
    @Insert
    suspend fun insert(event: AuditEventEntity)

    @Query("SELECT COUNT(*) FROM audit_event")
    suspend fun count(): Int

    @Query("SELECT * FROM audit_event WHERE entity_type=:entityType AND entity_id=:entityId ORDER BY at DESC, id DESC LIMIT 1")
    suspend fun latest(entityType: String, entityId: String): AuditEventEntity?
}
