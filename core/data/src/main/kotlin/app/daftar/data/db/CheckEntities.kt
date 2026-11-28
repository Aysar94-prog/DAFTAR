package app.daftar.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/** 04 §3.5: nullable draft fields; INV-14 is enforced by Triggers at activation. */
@Entity(tableName = "check_instrument", foreignKeys = [
    ForeignKey(entity = UserCurrencyEntity::class, parentColumns = ["code"], childColumns = ["currency"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["image_document_id"], onDelete = ForeignKey.RESTRICT),
], indices = [Index(value = ["status", "due_date"]), Index("check_number"), Index("currency"), Index("category_id"), Index("image_document_id")])
data class CheckEntity(
    @PrimaryKey val id: String,
    val direction: String = "OUTGOING",
    val status: String = "DRAFT",
    @ColumnInfo(name = "processing_state") val processingState: String = "NONE",
    @ColumnInfo(name = "check_number") val checkNumber: String? = null,
    @ColumnInfo(name = "bank_name") val bankName: String? = null,
    val payee: String? = null,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long? = null,
    val currency: String? = null,
    @ColumnInfo(name = "due_date") val dueDate: String? = null,
    @ColumnInfo(name = "original_due_date") val originalDueDate: String? = null,
    @ColumnInfo(name = "due_revision") val dueRevision: Int = 0,
    val purpose: String? = null,
    val classification: String? = null,
    @ColumnInfo(name = "category_id") val categoryId: String? = null,
    @ColumnInfo(name = "image_document_id") val imageDocumentId: String? = null,
    @ColumnInfo(name = "confirmed_at") val confirmedAt: Long? = null,
    @ColumnInfo(name = "processed_at") val processedAt: Long? = null,
    @ColumnInfo(name = "processed_zone") val processedZone: String? = null,
    @ColumnInfo(name = "reminder_offsets") val reminderOffsets: Int = 0,
    val note: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val version: Int = 1,
)

@Entity(tableName = "check_settlement", foreignKeys = [
    ForeignKey(entity = CheckEntity::class, parentColumns = ["id"], childColumns = ["check_id"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = MoneyMovementEntity::class, parentColumns = ["id"], childColumns = ["movement_id"], onDelete = ForeignKey.RESTRICT),
], indices = [Index("check_id"), Index(value = ["movement_id"], unique = true), Index(value = ["operation_key"], unique = true)])
data class CheckSettlementEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "check_id") val checkId: String,
    @ColumnInfo(name = "movement_id") val movementId: String,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    @ColumnInfo(name = "due_revision") val dueRevision: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "reversed_at") val reversedAt: Long? = null,
    @ColumnInfo(name = "operation_key") val operationKey: String,
)

@Entity(tableName = "check_ocr_suggestion", foreignKeys = [
    ForeignKey(entity = CheckEntity::class, parentColumns = ["id"], childColumns = ["check_id"], onDelete = ForeignKey.RESTRICT),
], indices = [Index("check_id")])
data class CheckOcrSuggestionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "check_id") val checkId: String,
    val field: String,
    @ColumnInfo(name = "suggested_value") val suggestedValue: String,
    val confidence: Double,
    @ColumnInfo(name = "ocr_run_id") val ocrRunId: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(tableName = "check_document", primaryKeys = ["check_id", "document_id"], foreignKeys = [
    ForeignKey(entity = CheckEntity::class, parentColumns = ["id"], childColumns = ["check_id"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["document_id"], onDelete = ForeignKey.RESTRICT),
], indices = [Index("document_id")])
data class CheckDocumentEntity(
    @ColumnInfo(name = "check_id") val checkId: String,
    @ColumnInfo(name = "document_id") val documentId: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

@Entity(tableName = "debt_check_link", foreignKeys = [
    ForeignKey(entity = DebtEntity::class, parentColumns = ["id"], childColumns = ["debt_id"], onDelete = ForeignKey.RESTRICT),
    ForeignKey(entity = CheckEntity::class, parentColumns = ["id"], childColumns = ["check_id"], onDelete = ForeignKey.RESTRICT),
], indices = [Index("debt_id"), Index("check_id"), Index(value = ["operation_key"], unique = true)])
data class DebtCheckLinkEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "debt_id") val debtId: String,
    @ColumnInfo(name = "check_id") val checkId: String,
    @ColumnInfo(name = "link_type") val linkType: String,
    @ColumnInfo(name = "overlap_amount_minor") val overlapAmountMinor: Long?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "removed_at") val removedAt: Long? = null,
    @ColumnInfo(name = "operation_key") val operationKey: String,
)

@Dao
interface CheckDao {
    @Query("SELECT * FROM audit_event WHERE entity_type='check_instrument' AND entity_id=:id AND action='CHECK_REPAIRED' ORDER BY at DESC")
    suspend fun repairHistory(id: String): List<AuditEventEntity>
    @Query("SELECT * FROM due_date_change WHERE target_type='CHECK' AND target_id=:id ORDER BY changed_at,new_revision")
    suspend fun dueDateChanges(id: String): List<DueDateChangeEntity>
    @Query("SELECT * FROM check_settlement WHERE reversed_at IS NULL")
    fun observeActiveSettlements(): Flow<List<CheckSettlementEntity>>
    @Query("SELECT * FROM check_settlement WHERE reversed_at IS NULL")
    suspend fun activeSettlements(): List<CheckSettlementEntity>
    @Query("SELECT * FROM debt_check_link WHERE removed_at IS NULL")
    suspend fun activeLinks(): List<DebtCheckLinkEntity>
    @Query("SELECT quote(amount_minor) FROM check_instrument WHERE id = :id")
    suspend fun storedAmountLiteral(id: String): String?
    @Query("SELECT typeof(amount_minor) FROM check_instrument WHERE id = :id")
    suspend fun amountStorageType(id: String): String?
    @Query("SELECT * FROM check_instrument WHERE status IN ('UPCOMING','POSTPONED') ORDER BY due_date, id")
    suspend fun dueCandidates(): List<CheckEntity>
    @Query("SELECT * FROM check_settlement WHERE check_id = :id AND reversed_at IS NULL LIMIT 1")
    suspend fun liveSettlement(id: String): CheckSettlementEntity?
    @Query("UPDATE check_instrument SET processing_state = :state, version = version + 1 WHERE id = :id AND version = :version")
    suspend fun markProcessing(id: String, state: String, version: Int): Int
    @Query("UPDATE check_settlement SET reversed_at = :at WHERE id = :id AND reversed_at IS NULL")
    suspend fun markSettlementReversed(id: String, at: Long): Int

    @Insert suspend fun insert(row: CheckEntity)
    @Insert suspend fun insertSettlement(row: CheckSettlementEntity)
    @Insert suspend fun insertSuggestion(row: CheckOcrSuggestionEntity)
    @Insert suspend fun insertDocument(row: CheckDocumentEntity)
    @Insert suspend fun insertLink(row: DebtCheckLinkEntity)
    @Update suspend fun update(row: CheckEntity): Int
    @Query("DELETE FROM check_instrument WHERE id = :id") suspend fun deleteCheck(id: String): Int
    @Query("SELECT * FROM debt_check_link WHERE check_id = :id AND removed_at IS NULL AND link_type = 'COVERS'")
    suspend fun coverageLinks(id: String): List<DebtCheckLinkEntity>
    @Query("SELECT COUNT(*) FROM debt_check_link WHERE check_id = :id") suspend fun linkHistoryCount(id: String): Int
    @Query("DELETE FROM check_document WHERE check_id = :id") suspend fun deleteDocumentLinks(id: String)
    @Query("DELETE FROM check_ocr_suggestion WHERE check_id = :id") suspend fun deleteSuggestions(id: String)
    @Query("SELECT * FROM check_instrument WHERE id = :id") fun observe(id: String): Flow<CheckEntity?>
    @Query("SELECT * FROM debt_check_link WHERE removed_at IS NULL") fun observeLinks(): Flow<List<DebtCheckLinkEntity>>
    @Query("SELECT * FROM check_instrument WHERE id = :id") suspend fun find(id: String): CheckEntity?
    @Query("SELECT * FROM check_instrument ORDER BY created_at DESC") suspend fun all(): List<CheckEntity>
    @Query("SELECT * FROM check_instrument ORDER BY created_at DESC") fun observeAll(): Flow<List<CheckEntity>>
    @Query("SELECT * FROM check_instrument WHERE id <> :id AND check_number = :number AND COALESCE(bank_name, '') = :bank")
    suspend fun duplicates(id: String, number: String, bank: String): List<CheckEntity>
    @Query("SELECT * FROM check_settlement WHERE check_id = :id ORDER BY created_at") suspend fun settlements(id: String): List<CheckSettlementEntity>
    @Query("SELECT * FROM check_settlement WHERE movement_id = :id AND reversed_at IS NULL") suspend fun activeSettlementForMovement(id: String): CheckSettlementEntity?
    @Query("SELECT * FROM check_ocr_suggestion WHERE check_id = :id") suspend fun suggestions(id: String): List<CheckOcrSuggestionEntity>
    @Query("SELECT document_id FROM check_document WHERE check_id = :id") suspend fun documentIds(id: String): List<String>
    @Query("SELECT * FROM debt_check_link WHERE id = :id") suspend fun findLink(id: String): DebtCheckLinkEntity?
    @Query("SELECT * FROM debt_check_link WHERE debt_id = :id AND removed_at IS NULL") suspend fun linksForDebt(id: String): List<DebtCheckLinkEntity>
    @Query("SELECT * FROM debt_check_link WHERE debt_id = :debtId AND check_id = :checkId AND removed_at IS NULL")
    suspend fun liveLink(debtId: String, checkId: String): DebtCheckLinkEntity?
    @Query("UPDATE debt_check_link SET removed_at = :at WHERE id = :id AND removed_at IS NULL") suspend fun removeLink(id: String, at: Long): Int
}
