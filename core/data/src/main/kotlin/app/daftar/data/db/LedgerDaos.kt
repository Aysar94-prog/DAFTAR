package app.daftar.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** One aggregate row: sum of non-reversed movements for a currency/direction/classification. */
data class AggregateRow(
    val currency: String,
    val direction: String,
    val classification: String,
    @ColumnInfo(name = "total_minor") val totalMinor: Long,
)

data class BalanceRow(
    val currency: String,
    @ColumnInfo(name = "net_minor") val netMinor: Long,
)

/** A movement joined with its category kind and reversal state (for mapping to the domain). */
data class MovementWithState(
    val id: String,
    val direction: String,
    val classification: String,
    @ColumnInfo(name = "category_id") val categoryId: String?,
    @ColumnInfo(name = "category_kind") val categoryKind: String?,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    val currency: String,
    @ColumnInfo(name = "effective_date") val effectiveDate: String,
    @ColumnInfo(name = "source_type") val sourceType: String,
    val provenance: String,
    val note: String?,
    @ColumnInfo(name = "supersedes_id") val supersedesId: String?,
    val version: Int,
    val reversed: Boolean,
)

@Dao
interface CurrencyDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(currency: UserCurrencyEntity): Long

    @Query("SELECT * FROM user_currency ORDER BY is_default DESC, code")
    suspend fun all(): List<UserCurrencyEntity>

    @Query("SELECT * FROM user_currency ORDER BY is_default DESC, code")
    fun observeAll(): Flow<List<UserCurrencyEntity>>

    @Query("SELECT * FROM user_currency WHERE code = :code")
    suspend fun find(code: String): UserCurrencyEntity?

    @Query("UPDATE user_currency SET is_default = 0 WHERE is_default = 1")
    suspend fun clearDefault()

    @Query("UPDATE user_currency SET is_default = 1 WHERE code = :code")
    suspend fun markDefault(code: String)
}

@Dao
interface OpeningBalanceDao {
    @Query("SELECT * FROM opening_balance WHERE currency = :currency")
    suspend fun find(currency: String): OpeningBalanceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(balance: OpeningBalanceEntity)

    @Insert
    suspend fun insertHistory(entry: OpeningBalanceHistoryEntity)

    @Query("SELECT * FROM opening_balance_history WHERE currency = :currency ORDER BY changed_at")
    suspend fun history(currency: String): List<OpeningBalanceHistoryEntity>

    @Query("SELECT * FROM opening_balance")
    suspend fun all(): List<OpeningBalanceEntity>

    @Query("SELECT * FROM opening_balance")
    fun observeAll(): Flow<List<OpeningBalanceEntity>>
}

@Dao
interface CategoryDao {
    @Insert
    suspend fun insert(category: CategoryEntity)

    @Query("SELECT * FROM category WHERE id = :id")
    suspend fun find(id: String): CategoryEntity?

    @Query("SELECT * FROM category WHERE kind = :kind AND archived_at IS NULL ORDER BY sort_order")
    suspend fun active(kind: String): List<CategoryEntity>

    @Query("SELECT * FROM category ORDER BY kind, sort_order")
    suspend fun all(): List<CategoryEntity>

    @Query("SELECT * FROM category ORDER BY kind, archived_at IS NOT NULL, sort_order")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT COALESCE(MAX(sort_order), 0) FROM category WHERE kind = :kind")
    suspend fun maxSortOrder(kind: String): Int

    @Query("UPDATE category SET custom_name = :name, icon = :icon, color = :color WHERE id = :id")
    suspend fun updateAppearance(id: String, name: String, icon: String, color: String): Int

    @Query("UPDATE category SET icon = :icon WHERE id = :id")
    suspend fun updateIcon(id: String, icon: String): Int

    @Query("UPDATE category SET archived_at = :at WHERE id = :id AND archived_at IS NULL")
    suspend fun archive(id: String, at: Long): Int

    @Query("UPDATE category SET archived_at = NULL WHERE id = :id")
    suspend fun unarchive(id: String): Int

    @Query("UPDATE category SET archived_at = :at, merged_into_id = :targetId WHERE id = :id")
    suspend fun markMerged(id: String, targetId: String, at: Long): Int

    @Query("DELETE FROM category WHERE id = :id")
    suspend fun delete(id: String): Int

    /** Movements of any state that reference the category (history counts as use, INV-29). */
    @Query("SELECT COUNT(*) FROM money_movement WHERE category_id = :id")
    suspend fun usageCount(id: String): Int

    @Query("SELECT COUNT(*) FROM money_movement WHERE category_id = :id")
    fun observeUsageCount(id: String): Flow<Int>
}

@Dao
interface CategoryMonthlyBudgetDao {
    @Query("SELECT * FROM category_monthly_budget ORDER BY category_id, currency, effective_month")
    fun observeAll(): Flow<List<CategoryMonthlyBudgetEntity>>

    @Query("SELECT * FROM category_monthly_budget WHERE category_id=:categoryId AND currency=:currency AND effective_month=:month LIMIT 1")
    suspend fun findExact(categoryId: String, currency: String, month: String): CategoryMonthlyBudgetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(budget: CategoryMonthlyBudgetEntity)

    @Query("DELETE FROM category_monthly_budget WHERE category_id=:categoryId AND currency=:currency AND effective_month=:month")
    suspend fun deleteExact(categoryId: String, currency: String, month: String): Int

    @Query("""SELECT * FROM category_monthly_budget WHERE category_id=:categoryId AND currency=:currency
        AND effective_month<=:month AND (effective_month=:month OR apply_forward=1)
        ORDER BY effective_month DESC LIMIT 1""")
    suspend fun resolve(categoryId: String, currency: String, month: String): CategoryMonthlyBudgetEntity?
}

@Dao
interface MovementDao {
    @Insert suspend fun insertProvenanceChange(change: ProvenanceChangeEntity)
    @Query("UPDATE money_movement SET provenance = 'USER_CONFIRMED', version = version + 1 WHERE id = :id AND version = :version AND provenance = 'AUTO_ASSUMED'")
    suspend fun confirmProvenance(id: String, version: Int): Int

    @Insert
    suspend fun insert(movement: MoneyMovementEntity)

    @Insert
    suspend fun insertReversal(reversal: MovementReversalEntity)

    @Insert
    suspend fun insertClassificationChange(change: MovementClassificationChangeEntity)

    @Insert
    suspend fun insertDocumentLink(link: MovementDocumentEntity)

    @Query(
        """UPDATE money_movement SET classification = :classification, category_id = :categoryId, version = version + 1
           WHERE id = :id AND version = :expectedVersion""",
    )
    suspend fun updateClassification(id: String, classification: String, categoryId: String?, expectedVersion: Int): Int

    @Query("UPDATE money_movement SET note = :note, version = version + 1 WHERE id = :id AND version = :expectedVersion")
    suspend fun updateNote(id: String, note: String?, expectedVersion: Int): Int

    @Query(SELECT_WITH_STATE + " WHERE m.id = :id")
    suspend fun find(id: String): MovementWithState?

    @Query(SELECT_WITH_STATE + " ORDER BY m.effective_date DESC, m.created_at DESC")
    suspend fun all(): List<MovementWithState>

    /** Home needs month detail, all review candidates/paid checks, and the five latest live rows;
     * historical classified rows are represented by the same SQL balance/period aggregates.
     */
    @Query(SELECT_WITH_STATE + """ WHERE m.effective_date BETWEEN :start AND :endInclusive
        OR m.classification = 'OTHER_OUTFLOW'
        OR m.id IN (SELECT movement_id FROM check_settlement)
        OR m.id IN (SELECT recent.id FROM money_movement recent
            WHERE NOT EXISTS (SELECT 1 FROM movement_reversal rr WHERE rr.movement_id = recent.id)
            ORDER BY recent.effective_date DESC, recent.created_at DESC LIMIT 5)
        ORDER BY m.effective_date DESC, m.created_at DESC""")
    suspend fun dashboardRows(start: String, endInclusive: String): List<MovementWithState>

    @Query(SELECT_WITH_STATE + " ORDER BY m.effective_date DESC, m.created_at DESC")
    fun observeAll(): Flow<List<MovementWithState>>

    @Query(SELECT_WITH_STATE + " WHERE m.id = :id")
    fun observe(id: String): Flow<MovementWithState?>

    /** Movements the user deleted (SCR-09); corrections are not offered for restore. */
    @Query(
        SELECT_WITH_STATE + """ WHERE EXISTS (SELECT 1 FROM movement_reversal r WHERE r.movement_id = m.id AND r.reason = 'USER_DELETE')
           AND NOT EXISTS (SELECT 1 FROM money_movement s WHERE s.supersedes_id = m.id)
           ORDER BY m.effective_date DESC""",
    )
    fun observeUserDeleted(): Flow<List<MovementWithState>>

    /**
     * Possible duplicate (02 §10): same amount, currency, category and date, live, created in the
     * last [windowMs]. Only a warning — never a rejection.
     */
    @Query(
        """SELECT COUNT(*) FROM money_movement m
           WHERE m.amount_minor = :amountMinor AND m.currency = :currency AND m.category_id IS :categoryId
             AND m.effective_date = :date AND m.created_at >= :sinceEpochMs
             AND NOT EXISTS (SELECT 1 FROM movement_reversal r WHERE r.movement_id = m.id)""",
    )
    suspend fun countSimilarRecent(amountMinor: Long, currency: String, categoryId: String?, date: String, sinceEpochMs: Long): Int

    @Query(
        """SELECT h.* FROM movement_classification_change h WHERE h.movement_id = :movementId ORDER BY h.changed_at""",
    )
    suspend fun classificationHistory(movementId: String): List<MovementClassificationChangeEntity>

    /** The movement this one superseded (correction / restore chain), if any. */
    @Query(SELECT_WITH_STATE + " WHERE m.id = (SELECT supersedes_id FROM money_movement WHERE id = :id)")
    suspend fun superseded(id: String): MovementWithState?

    /** Merge (UC-06): moves every movement of one category to another of the same kind. */
    @Query("UPDATE money_movement SET category_id = :targetId, version = version + 1 WHERE category_id = :sourceId")
    suspend fun reassignCategory(sourceId: String, targetId: String): Int

    @Query("SELECT movement_id FROM movement_document WHERE movement_id = :movementId")
    suspend fun documentLinks(movementId: String): List<String>

    @Query("SELECT document_id FROM movement_document WHERE movement_id = :movementId")
    suspend fun documentIds(movementId: String): List<String>

    @Query("SELECT reason FROM movement_reversal WHERE movement_id = :movementId")
    suspend fun reversalReason(movementId: String): String?

    @Query("SELECT COUNT(*) FROM money_movement")
    suspend fun count(): Int

    /** Totals per currency/direction/classification for a period (02 §6), reversed excluded. */
    @Query(AGGREGATE_SQL)
    suspend fun aggregates(start: String, endInclusive: String): List<AggregateRow>

    @Query(AGGREGATE_SQL)
    fun observeAggregates(start: String, endInclusive: String): Flow<List<AggregateRow>>

    /** Net IN − OUT per currency up to and including [asOf] (opening balance added by the repository). */
    @Query(BALANCE_SQL)
    suspend fun netByCurrency(asOf: String): List<BalanceRow>

    @Query(BALANCE_SQL)
    fun observeNetByCurrency(asOf: String): Flow<List<BalanceRow>>

    companion object {
        const val SELECT_WITH_STATE = """
            SELECT m.id, m.direction, m.classification, m.category_id, c.kind AS category_kind, m.amount_minor,
                   m.currency, m.effective_date, m.source_type, m.provenance, m.note, m.supersedes_id, m.version,
                   EXISTS (SELECT 1 FROM movement_reversal r WHERE r.movement_id = m.id) AS reversed
            FROM money_movement m LEFT JOIN category c ON c.id = m.category_id"""

        const val AGGREGATE_SQL = """
            SELECT m.currency, m.direction, m.classification, SUM(m.amount_minor) AS total_minor
            FROM money_movement m
            WHERE m.effective_date BETWEEN :start AND :endInclusive
              AND NOT EXISTS (SELECT 1 FROM movement_reversal r WHERE r.movement_id = m.id)
            GROUP BY m.currency, m.direction, m.classification"""

        const val BALANCE_SQL = """
            SELECT m.currency,
                   SUM(CASE m.direction WHEN 'IN' THEN m.amount_minor ELSE -m.amount_minor END) AS net_minor
            FROM money_movement m
            WHERE m.effective_date <= :asOf
              AND NOT EXISTS (SELECT 1 FROM movement_reversal r WHERE r.movement_id = m.id)
            GROUP BY m.currency"""
    }
}
