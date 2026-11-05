package app.daftar.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** A materialized installment series (02 §9.4, 04 §3.5); every installment is its own obligation. */
@Entity(
    tableName = "obligation_series",
    foreignKeys = [
        ForeignKey(entity = UserCurrencyEntity::class, parentColumns = ["code"], childColumns = ["currency"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index("currency"), Index("category_id")],
)
data class ObligationSeriesEntity(
    @PrimaryKey val id: String,
    val title: String,
    val type: String,
    val count: Int,
    val frequency: String,
    @ColumnInfo(name = "first_due_date") val firstDueDate: String,
    /** Per-installment base amount; with `remainder_rule = LAST` the last one may be larger. */
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    val currency: String,
    @ColumnInfo(name = "category_id") val categoryId: String,
    @ColumnInfo(name = "remainder_rule") val remainderRule: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** A bill or installment (04 §3.5). Status changes only through FinancialOps; triggers guard INV-22. */
@Entity(
    tableName = "obligation",
    foreignKeys = [
        ForeignKey(entity = UserCurrencyEntity::class, parentColumns = ["code"], childColumns = ["currency"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = ObligationSeriesEntity::class, parentColumns = ["id"], childColumns = ["series_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [
        Index(value = ["status", "due_date"]),
        Index("currency"),
        Index("category_id"),
        Index(value = ["series_id", "series_index"], unique = true),
    ],
)
data class ObligationEntity(
    @PrimaryKey val id: String,
    val type: String,
    val title: String,
    @ColumnInfo(name = "expected_amount_minor") val expectedAmountMinor: Long,
    val currency: String,
    @ColumnInfo(name = "category_id") val categoryId: String,
    @ColumnInfo(name = "due_date") val dueDate: String,
    @ColumnInfo(name = "original_due_date") val originalDueDate: String,
    @ColumnInfo(name = "due_revision") val dueRevision: Int,
    val status: String,
    @ColumnInfo(name = "series_id") val seriesId: String?,
    @ColumnInfo(name = "series_index") val seriesIndex: Int?,
    /** Bitmask over {1, 3, 7, 14} days before due (used from M05). */
    @ColumnInfo(name = "reminder_offsets") val reminderOffsets: Int,
    val note: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "cancelled_at") val cancelledAt: Long?,
    val version: Int,
)

/**
 * The movement that paid an obligation (DR-39). A movement settles at most one obligation
 * (unique `movement_id`); at most one non-reversed settlement per obligation (INV-22, trigger).
 */
@Entity(
    tableName = "obligation_settlement",
    foreignKeys = [
        ForeignKey(entity = ObligationEntity::class, parentColumns = ["id"], childColumns = ["obligation_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = MoneyMovementEntity::class, parentColumns = ["id"], childColumns = ["movement_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index("obligation_id"), Index(value = ["movement_id"], unique = true), Index(value = ["operation_key"], unique = true)],
)
data class ObligationSettlementEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "obligation_id") val obligationId: String,
    @ColumnInfo(name = "movement_id") val movementId: String,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "reversed_at") val reversedAt: Long?,
    @ColumnInfo(name = "operation_key") val operationKey: String,
)

/** Documents attached to an obligation (04 §3.7, same shape as movement_document). */
@Entity(
    tableName = "obligation_document",
    primaryKeys = ["obligation_id", "document_id"],
    foreignKeys = [
        ForeignKey(entity = ObligationEntity::class, parentColumns = ["id"], childColumns = ["obligation_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["document_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index("document_id")],
)
data class ObligationDocumentEntity(
    @ColumnInfo(name = "obligation_id") val obligationId: String,
    @ColumnInfo(name = "document_id") val documentId: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** Postponement history for checks and obligations (04 §3.7); append-only audit, no polymorphic FK. */
@Entity(tableName = "due_date_change", indices = [Index(value = ["target_type", "target_id"])])
data class DueDateChangeEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "target_type") val targetType: String,
    @ColumnInfo(name = "target_id") val targetId: String,
    @ColumnInfo(name = "old_date") val oldDate: String,
    @ColumnInfo(name = "new_date") val newDate: String,
    @ColumnInfo(name = "new_revision") val newRevision: Int,
    @ColumnInfo(name = "changed_at") val changedAt: Long,
    val reason: String?,
)
