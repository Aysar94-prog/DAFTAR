package app.daftar.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Currencies the user enabled; exactly one default (enforced by trigger). 04 §3.1 */
@Entity(tableName = "user_currency")
data class UserCurrencyEntity(
    @PrimaryKey val code: String,
    @ColumnInfo(name = "is_default") val isDefault: Boolean,
    @ColumnInfo(name = "enabled_at") val enabledAt: Long,
)

/** One opening balance per currency; not a movement (DR-15). */
@Entity(
    tableName = "opening_balance",
    foreignKeys = [ForeignKey(entity = UserCurrencyEntity::class, parentColumns = ["code"], childColumns = ["currency"], onDelete = ForeignKey.RESTRICT)],
)
data class OpeningBalanceEntity(
    @PrimaryKey val currency: String,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    @ColumnInfo(name = "effective_date") val effectiveDate: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** Audit of every opening-balance change (DR-16). */
@Entity(tableName = "opening_balance_history", indices = [Index("currency")])
data class OpeningBalanceHistoryEntity(
    @PrimaryKey val id: String,
    val currency: String,
    @ColumnInfo(name = "old_amount_minor") val oldAmountMinor: Long?,
    @ColumnInfo(name = "new_amount_minor") val newAmountMinor: Long,
    @ColumnInfo(name = "old_effective_date") val oldEffectiveDate: String?,
    @ColumnInfo(name = "new_effective_date") val newEffectiveDate: String,
    @ColumnInfo(name = "changed_at") val changedAt: Long,
)

/** Income/expense categories (04 §3.2). Used categories are archived, never deleted (INV-29). */
@Entity(
    tableName = "category",
    foreignKeys = [ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["merged_into_id"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index("merged_into_id"), Index(value = ["kind", "sort_order"])],
)
data class CategoryEntity(
    @PrimaryKey val id: String,
    val kind: String,
    @ColumnInfo(name = "name_res_key") val nameResKey: String?,
    @ColumnInfo(name = "custom_name") val customName: String?,
    val icon: String,
    val color: String,
    @ColumnInfo(name = "is_system_other") val isSystemOther: Boolean,
    @ColumnInfo(name = "archived_at") val archivedAt: Long?,
    @ColumnInfo(name = "merged_into_id") val mergedIntoId: String?,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
)

/** Optional per-month expense limits; applyForward carries the value to following months. */
@Entity(
    tableName = "category_monthly_budget",
    primaryKeys = ["category_id", "currency", "effective_month"],
    foreignKeys = [
        ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = UserCurrencyEntity::class, parentColumns = ["code"], childColumns = ["currency"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index("currency"), Index("effective_month")],
)
data class CategoryMonthlyBudgetEntity(
    @ColumnInfo(name = "category_id") val categoryId: String,
    val currency: String,
    @ColumnInfo(name = "effective_month") val effectiveMonth: String,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    @ColumnInfo(name = "apply_forward") val applyForward: Boolean,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
) {
    init {
        require(effectiveMonth.matches(Regex("\\d{4}-\\d{2}")))
        require(amountMinor >= 0)
    }
}

/**
 * The ledger (04 §3.3, ADR-003): the single source of truth for money that actually moved.
 * Financial fields are immutable once posted and rows are never deleted (triggers); corrections
 * are a reversal plus a superseding movement. [operationKey] is unique; the matching operation_log
 * row is written last in the same transaction (FinancialOps), so it is not a foreign key.
 */
@Entity(
    tableName = "money_movement",
    foreignKeys = [
        ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["category_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = UserCurrencyEntity::class, parentColumns = ["code"], childColumns = ["currency"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = MoneyMovementEntity::class, parentColumns = ["id"], childColumns = ["supersedes_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [
        Index(value = ["currency", "effective_date"]),
        Index(value = ["classification", "effective_date"]),
        Index(value = ["category_id", "effective_date"]),
        Index(value = ["supersedes_id"], unique = true),
        Index(value = ["operation_key"], unique = true),
    ],
)
data class MoneyMovementEntity(
    @PrimaryKey val id: String,
    val direction: String,
    val classification: String,
    @ColumnInfo(name = "category_id") val categoryId: String?,
    @ColumnInfo(name = "amount_minor") val amountMinor: Long,
    val currency: String,
    @ColumnInfo(name = "effective_date") val effectiveDate: String,
    @ColumnInfo(name = "source_type") val sourceType: String,
    val provenance: String,
    val note: String?,
    @ColumnInfo(name = "supersedes_id") val supersedesId: String?,
    @ColumnInfo(name = "operation_key") val operationKey: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "created_zone") val createdZone: String,
    val version: Int,
)

/** Reversal of a posted movement (INV-04: at most one; append-only). */
@Entity(
    tableName = "movement_reversal",
    foreignKeys = [ForeignKey(entity = MoneyMovementEntity::class, parentColumns = ["id"], childColumns = ["movement_id"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index(value = ["movement_id"], unique = true), Index(value = ["operation_key"], unique = true)],
)
data class MovementReversalEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "movement_id") val movementId: String,
    val reason: String,
    @ColumnInfo(name = "reversed_at") val reversedAt: Long,
    @ColumnInfo(name = "operation_key") val operationKey: String,
)

/** Audit of reclassifications (DR-20); the movement amount never changes. */
@Entity(
    tableName = "movement_classification_change",
    foreignKeys = [ForeignKey(entity = MoneyMovementEntity::class, parentColumns = ["id"], childColumns = ["movement_id"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index("movement_id"), Index(value = ["operation_key"], unique = true)],
)
data class MovementClassificationChangeEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "movement_id") val movementId: String,
    @ColumnInfo(name = "from_classification") val fromClassification: String,
    @ColumnInfo(name = "to_classification") val toClassification: String,
    @ColumnInfo(name = "from_category_id") val fromCategoryId: String?,
    @ColumnInfo(name = "to_category_id") val toCategoryId: String?,
    @ColumnInfo(name = "changed_at") val changedAt: Long,
    val trigger: String,
    @ColumnInfo(name = "operation_key") val operationKey: String,
)

/** Audit of provenance upgrades AUTO_ASSUMED -> USER_CONFIRMED (used from M04). */
@Entity(
    tableName = "provenance_change",
    foreignKeys = [ForeignKey(entity = MoneyMovementEntity::class, parentColumns = ["id"], childColumns = ["movement_id"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index("movement_id")],
)
data class ProvenanceChangeEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "movement_id") val movementId: String,
    @ColumnInfo(name = "from_provenance") val fromProvenance: String,
    @ColumnInfo(name = "to_provenance") val toProvenance: String,
    @ColumnInfo(name = "changed_at") val changedAt: Long,
)

/** Documents attached to a movement (many-to-many with real foreign keys, 04 §3.7). */
@Entity(
    tableName = "movement_document",
    primaryKeys = ["movement_id", "document_id"],
    foreignKeys = [
        ForeignKey(entity = MoneyMovementEntity::class, parentColumns = ["id"], childColumns = ["movement_id"], onDelete = ForeignKey.RESTRICT),
        ForeignKey(entity = DocumentEntity::class, parentColumns = ["id"], childColumns = ["document_id"], onDelete = ForeignKey.RESTRICT),
    ],
    indices = [Index("document_id")],
)
data class MovementDocumentEntity(
    @ColumnInfo(name = "movement_id") val movementId: String,
    @ColumnInfo(name = "document_id") val documentId: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)
