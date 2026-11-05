package app.daftar.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Idempotency log (04 §3.3, DR-12): every financial operation inserts its key here inside the
 * same transaction; a repeated key returns the earlier result instead of writing twice.
 * Append-only — enforced by trigger (see [Triggers]).
 */
@Entity(tableName = "operation_log")
data class OperationLogEntity(
    @PrimaryKey @ColumnInfo(name = "operation_key") val operationKey: String,
    @ColumnInfo(name = "operation_type") val operationType: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "result_ref") val resultRef: String?,
)

/** Audit trail for non-financial edits (04 §3.8). Never contains document content. */
@Entity(tableName = "audit_event")
data class AuditEventEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "entity_type") val entityType: String,
    @ColumnInfo(name = "entity_id") val entityId: String,
    val action: String,
    @ColumnInfo(name = "before_json") val beforeJson: String?,
    @ColumnInfo(name = "after_json") val afterJson: String?,
    val at: Long,
)
