package app.daftar.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * A debt (04 §3.4). [remainingCachedMinor] and [statusCached] are a cache recomputed inside every
 * settlement transaction (INV-12); [originationMovementId] is set only for cash loans that moved
 * money in Daftar (DR-24/25).
 */
@Entity(
    tableName = "debt",
    foreignKeys = [
        ForeignKey(entity = UserCurrencyEntity::class, parentColumns = ["code"], childColumns = ["currency"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = MoneyMovementEntity::class, parentColumns = ["id"], childColumns = ["origination_movement_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [
        Index(value = ["direction", "status_cached"]),
        Index("currency"),
        Index("category_id"),
        Index(value = ["origination_movement_id"], unique = true),
    ],
)
data class DebtEntity(
    @PrimaryKey val id: String,
    val direction: String,
    @ColumnInfo(name = "origination_type") val originationType: String,
    @ColumnInfo(name = "counterparty_name") val counterpartyName: String,
    @ColumnInfo(name = "original_amount_minor") val originalAmountMinor: Long,
    val currency: String,
    @ColumnInfo(name = "debt_date") val debtDate: String,
    @ColumnInfo(name = "due_date") val dueDate: String?,
    val description: String?,
    @ColumnInfo(name = "category_id") val categoryId: String?,
    @ColumnInfo(name = "pre_existing") val preExisting: Boolean,
    @ColumnInfo(name = "origination_movement_id") val originationMovementId: String?,
    @ColumnInfo(name = "remaining_cached_minor") val remainingCachedMinor: Long,
    @ColumnInfo(name = "status_cached") val statusCached: String,
    @ColumnInfo(name = "manual_close_reason") val manualCloseReason: String?,
    @ColumnInfo(name = "reminder_offsets") val reminderOffsets: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val version: Int,
)

/** A movement (new or existing) applied to a debt. Several debts may share one movement up to its amount (INV-19). */
@Entity(
    tableName = "debt_settlement",
    foreignKeys = [
        ForeignKey(entity = DebtEntity::class, parentColumns = ["id"], childColumns = ["debt_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = MoneyMovementEntity::class, parentColumns = ["id"], childColumns = ["movement_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index("debt_id"), Index("movement_id"), Index(value = ["operation_key"], unique = true)],
)
data class DebtSettlementEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "debt_id") val debtId: String,
    @ColumnInfo(name = "movement_id") val movementId: String,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "reversed_at") val reversedAt: Long?,
    @ColumnInfo(name = "operation_key") val operationKey: String,
)

@Entity(
    tableName = "debt_document",
    primaryKeys = ["debt_id", "document_id"],
    foreignKeys = [
        ForeignKey(entity = DebtEntity::class, parentColumns = ["id"], childColumns = ["debt_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["document_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index("document_id")],
)
data class DebtDocumentEntity(
    @ColumnInfo(name = "debt_id") val debtId: String,
    @ColumnInfo(name = "document_id") val documentId: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Dao
interface DebtDao {
    /** Only derived cache mismatches; original amounts and settlements remain authoritative. */
    @Query("""SELECT d.* FROM debt d WHERE remaining_cached_minor != original_amount_minor -
        (SELECT COALESCE(SUM(amount_minor),0) FROM debt_settlement s WHERE s.debt_id=d.id AND s.reversed_at IS NULL)
        OR (status_cached != 'CLOSED_MANUALLY' AND status_cached != CASE
          WHEN remaining_cached_minor=0 THEN 'CLOSED'
          WHEN remaining_cached_minor=original_amount_minor THEN 'ACTIVE' ELSE 'PARTIALLY_PAID' END)""")
    suspend fun cacheMismatches(): List<DebtEntity>

    @Query("SELECT * FROM debt_settlement WHERE reversed_at IS NULL")
    fun observeActiveSettlements(): Flow<List<DebtSettlementEntity>>
    @Query("SELECT * FROM debt_settlement WHERE reversed_at IS NULL")
    suspend fun activeSettlements(): List<DebtSettlementEntity>
    @Insert
    suspend fun insert(debt: DebtEntity)

    @Insert
    suspend fun insertSettlement(settlement: DebtSettlementEntity)

    @Insert
    suspend fun insertDocumentLink(link: DebtDocumentEntity)

    @Query("SELECT * FROM debt WHERE id = :id")
    suspend fun find(id: String): DebtEntity?

    @Query("SELECT * FROM debt ORDER BY debt_date DESC, created_at DESC")
    suspend fun all(): List<DebtEntity>

    @Query("SELECT * FROM debt ORDER BY debt_date DESC, created_at DESC")
    fun observeAll(): Flow<List<DebtEntity>>

    @Query("SELECT * FROM debt WHERE id = :id")
    fun observe(id: String): Flow<DebtEntity?>

    @Query("SELECT * FROM debt WHERE origination_movement_id = :movementId")
    suspend fun byOriginationMovement(movementId: String): DebtEntity?

    @Query("SELECT * FROM debt_settlement WHERE debt_id = :debtId ORDER BY created_at")
    suspend fun settlements(debtId: String): List<DebtSettlementEntity>

    @Query("SELECT * FROM debt_settlement WHERE movement_id = :movementId AND reversed_at IS NULL")
    suspend fun liveSettlementsForMovement(movementId: String): List<DebtSettlementEntity>

    @Query("SELECT COUNT(*) FROM debt_settlement WHERE movement_id = :movementId")
    suspend fun settlementCountForMovement(movementId: String): Int

    @Query("SELECT COALESCE(SUM(amount_minor), 0) FROM debt_settlement WHERE debt_id = :debtId AND reversed_at IS NULL")
    suspend fun liveSettledSum(debtId: String): Long

    @Query("SELECT COALESCE(SUM(amount_minor), 0) FROM debt_settlement WHERE movement_id = :movementId AND reversed_at IS NULL")
    suspend fun liveAppliedFromMovement(movementId: String): Long

    @Query("UPDATE debt_settlement SET reversed_at = :at WHERE id = :id AND reversed_at IS NULL")
    suspend fun markSettlementReversed(id: String, at: Long): Int

    /** Cache refresh after any settlement change (INV-12); optimistic locking on the debt. */
    @Query(
        """UPDATE debt SET remaining_cached_minor = :remaining, status_cached = :status, manual_close_reason = :reason,
           version = version + 1 WHERE id = :id AND version = :expectedVersion""",
    )
    suspend fun updateState(id: String, remaining: Long, status: String, reason: String?, expectedVersion: Int): Int

    @Query("SELECT document_id FROM debt_document WHERE debt_id = :id ORDER BY created_at")
    suspend fun documentIds(id: String): List<String>

    @Query("SELECT * FROM debt_settlement WHERE debt_id = :debtId ORDER BY created_at DESC")
    fun observeSettlements(debtId: String): Flow<List<DebtSettlementEntity>>

    /** How much of each movement is already applied to debts (INV-19), for the apply sheet (SCR-25). */
    @Query("SELECT movement_id, SUM(amount_minor) AS applied_minor FROM debt_settlement WHERE reversed_at IS NULL GROUP BY movement_id")
    suspend fun appliedByMovement(): List<MovementApplied>
}

data class MovementApplied(
    @ColumnInfo(name = "movement_id") val movementId: String,
    @ColumnInfo(name = "applied_minor") val appliedMinor: Long,
)
