package app.daftar.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ObligationDao {
    @Query("SELECT * FROM obligation_settlement WHERE reversed_at IS NULL")
    suspend fun activeSettlements(): List<ObligationSettlementEntity>
    @Insert
    suspend fun insert(obligation: ObligationEntity)

    @Insert
    suspend fun insertSeries(series: ObligationSeriesEntity)

    @Insert
    suspend fun insertSettlement(settlement: ObligationSettlementEntity)

    @Insert
    suspend fun insertDueDateChange(change: DueDateChangeEntity)

    @Insert
    suspend fun insertDocumentLink(link: ObligationDocumentEntity)

    @Query("SELECT * FROM obligation WHERE id = :id")
    suspend fun find(id: String): ObligationEntity?

    @Query("SELECT * FROM obligation_series WHERE id = :id")
    suspend fun findSeries(id: String): ObligationSeriesEntity?

    @Query("SELECT * FROM obligation_series WHERE type = :type ORDER BY created_at DESC")
    suspend fun seriesByType(type: String): List<ObligationSeriesEntity>

    @Query("SELECT * FROM obligation WHERE series_id = :seriesId ORDER BY series_index")
    suspend fun bySeries(seriesId: String): List<ObligationEntity>

    @Query("SELECT * FROM obligation ORDER BY due_date, created_at")
    suspend fun all(): List<ObligationEntity>

    @Query("SELECT * FROM obligation ORDER BY due_date, created_at")
    fun observeAll(): Flow<List<ObligationEntity>>

    @Query("SELECT * FROM obligation WHERE id = :id")
    fun observe(id: String): Flow<ObligationEntity?>

    /** Status/revision change with optimistic locking; returns 0 when [expectedVersion] is stale. */
    @Query(
        """UPDATE obligation SET status = :status, due_revision = :dueRevision, cancelled_at = :cancelledAt,
           version = version + 1 WHERE id = :id AND version = :expectedVersion""",
    )
    suspend fun updateState(id: String, status: String, dueRevision: Int, cancelledAt: Long?, expectedVersion: Int): Int

    @Query(
        """UPDATE obligation SET status = :status, due_date = :dueDate, due_revision = :dueRevision,
           version = version + 1 WHERE id = :id AND version = :expectedVersion""",
    )
    suspend fun postpone(id: String, status: String, dueDate: String, dueRevision: Int, expectedVersion: Int): Int

    /** "This and following" (02 §9.4): only open installments change; paid ones never do. */
    @Query(
        """UPDATE obligation SET expected_amount_minor = :amountMinor, version = version + 1
           WHERE series_id = :seriesId AND series_index >= :fromIndex AND status IN ('PENDING','POSTPONED')""",
    )
    suspend fun updateOpenSeriesAmounts(seriesId: String, fromIndex: Int, amountMinor: Long): Int

    @Query("SELECT * FROM obligation_settlement WHERE obligation_id = :obligationId AND reversed_at IS NULL")
    suspend fun activeSettlement(obligationId: String): ObligationSettlementEntity?

    @Query("SELECT * FROM obligation_settlement WHERE reversed_at IS NULL")
    fun observeActiveSettlements(): Flow<List<ObligationSettlementEntity>>

    @Query("SELECT * FROM obligation_settlement WHERE movement_id = :movementId AND reversed_at IS NULL")
    suspend fun activeSettlementForMovement(movementId: String): ObligationSettlementEntity?

    @Query("SELECT COUNT(*) FROM obligation_settlement WHERE movement_id = :movementId")
    suspend fun settlementCountForMovement(movementId: String): Int

    @Query("SELECT * FROM obligation_settlement WHERE obligation_id = :obligationId ORDER BY created_at")
    suspend fun settlements(obligationId: String): List<ObligationSettlementEntity>

    @Query("UPDATE obligation_settlement SET reversed_at = :at WHERE id = :id AND reversed_at IS NULL")
    suspend fun markSettlementReversed(id: String, at: Long): Int

    @Query("SELECT * FROM due_date_change WHERE target_type = 'OBLIGATION' AND target_id = :id ORDER BY changed_at, new_revision")
    suspend fun dueDateChanges(id: String): List<DueDateChangeEntity>

    @Query("SELECT document_id FROM obligation_document WHERE obligation_id = :id ORDER BY created_at")
    suspend fun documentIds(id: String): List<String>
}
