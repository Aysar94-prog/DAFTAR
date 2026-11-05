package app.daftar.data.ops

import androidx.room.withTransaction
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.AuditEventEntity
import app.daftar.data.db.CategoryMonthlyBudgetEntity
import app.daftar.data.db.CategoryEntity
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.CategoryKind
import app.daftar.domain.time.AppClock
import java.util.UUID

/** Why a category change was refused. */
enum class CategoryError { NOT_FOUND, PROTECTED, IN_USE, KIND_MISMATCH, SAME_CATEGORY, NAME_REQUIRED, INVALID_BUDGET }

sealed interface CategoryResult {
    data class Ok(val id: String) : CategoryResult
    data class Refused(val error: CategoryError) : CategoryResult
}

/**
 * Category management (UC-06, FR-CAT-02..04, 02 §11). Categories with history are never deleted
 * (INV-29): they are archived, and the database's foreign keys enforce the same rule. Merging moves
 * every movement to the target in one audited transaction.
 */
class CategoryOps(private val db: AppDatabase, private val clock: AppClock) {

    private val categories = db.categoryDao()

    /** A selected expense icon is a small allow-listed emoji set, keeping saved display values safe. */
    suspend fun updateIcon(id: String, icon: String): CategoryResult = db.withTransaction {
        val category = categories.find(id) ?: return@withTransaction CategoryResult.Refused(CategoryError.NOT_FOUND)
        if (category.kind != CategoryKind.EXPENSE.name || category.isSystemOther || icon !in EXPENSE_ICONS) {
            return@withTransaction CategoryResult.Refused(CategoryError.PROTECTED)
        }
        categories.updateIcon(id, icon)
        audit(id, "CATEGORY_ICON_UPDATED")
        CategoryResult.Ok(id)
    }

    /** Save a budget preference without creating or changing a ledger movement. */
    suspend fun setMonthlyBudget(
        categoryId: String, currencyCode: String, month: String, amountMinor: Long, applyForward: Boolean,
    ): CategoryResult = db.withTransaction {
        val category = categories.find(categoryId) ?: return@withTransaction CategoryResult.Refused(CategoryError.NOT_FOUND)
        val currency = Currency.fromCode(currencyCode)
        val enabledCurrency = db.currencyDao().find(currencyCode)
        val canonicalMonth = runCatching { java.time.YearMonth.parse(month).toString() }.getOrNull()
        if (category.kind != CategoryKind.EXPENSE.name || category.isSystemOther || category.archivedAt != null ||
            currency == null || enabledCurrency == null || canonicalMonth != month || amountMinor < 0) {
            return@withTransaction CategoryResult.Refused(CategoryError.INVALID_BUDGET)
        }
        if (amountMinor > Money.maxFor(currency)) return@withTransaction CategoryResult.Refused(CategoryError.INVALID_BUDGET)
        db.categoryMonthlyBudgetDao().upsert(CategoryMonthlyBudgetEntity(
            categoryId, currencyCode, month, amountMinor, applyForward, clock.now().toEpochMilli(),
        ))
        audit(categoryId, "CATEGORY_MONTHLY_BUDGET_SET")
        CategoryResult.Ok(categoryId)
    }

    suspend fun resolveMonthlyBudget(categoryId: String, currencyCode: String, month: String): CategoryMonthlyBudgetEntity? =
        db.categoryMonthlyBudgetDao().resolve(categoryId, currencyCode, month)

    suspend fun create(kind: CategoryKind, name: String, icon: String, color: String): CategoryResult {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return CategoryResult.Refused(CategoryError.NAME_REQUIRED)
        val id = "user.${UUID.randomUUID()}"
        db.withTransaction {
            categories.insert(
                CategoryEntity(id, kind.name, nameResKey = null, customName = trimmed, icon = icon, color = color,
                    isSystemOther = false, archivedAt = null, mergedIntoId = null,
                    sortOrder = categories.maxSortOrder(kind.name) + 1),
            )
            audit(id, "CATEGORY_CREATED")
        }
        return CategoryResult.Ok(id)
    }

    /** Rename / change icon or colour. Historical movements keep their category (only its label changes). */
    suspend fun update(id: String, name: String, icon: String, color: String): CategoryResult {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return CategoryResult.Refused(CategoryError.NAME_REQUIRED)
        return db.withTransaction {
            if (categories.updateAppearance(id, trimmed, icon, color) != 1) return@withTransaction CategoryResult.Refused(CategoryError.NOT_FOUND)
            audit(id, "CATEGORY_UPDATED")
            CategoryResult.Ok(id)
        }
    }

    /** Hides a category from new entries; history keeps it. "Other" cannot be archived (FR-CAT-04). */
    suspend fun archive(id: String): CategoryResult = db.withTransaction {
        val c = categories.find(id) ?: return@withTransaction CategoryResult.Refused(CategoryError.NOT_FOUND)
        if (c.isSystemOther) return@withTransaction CategoryResult.Refused(CategoryError.PROTECTED)
        categories.archive(id, clock.now().toEpochMilli())
        audit(id, "CATEGORY_ARCHIVED")
        CategoryResult.Ok(id)
    }

    suspend fun unarchive(id: String): CategoryResult = db.withTransaction {
        val c = categories.find(id) ?: return@withTransaction CategoryResult.Refused(CategoryError.NOT_FOUND)
        if (c.mergedIntoId != null) return@withTransaction CategoryResult.Refused(CategoryError.PROTECTED)
        categories.unarchive(id)
        audit(id, "CATEGORY_UNARCHIVED")
        CategoryResult.Ok(id)
    }

    /** Deletes only a category that has never been used (TC-CAT-01); otherwise archive it. */
    suspend fun deleteIfUnused(id: String): CategoryResult = db.withTransaction {
        val c = categories.find(id) ?: return@withTransaction CategoryResult.Refused(CategoryError.NOT_FOUND)
        if (c.isSystemOther) return@withTransaction CategoryResult.Refused(CategoryError.PROTECTED)
        if (categories.usageCount(id) > 0) return@withTransaction CategoryResult.Refused(CategoryError.IN_USE)
        categories.delete(id)
        audit(id, "CATEGORY_DELETED")
        CategoryResult.Ok(id)
    }

    /**
     * Merges [sourceId] into [targetId] (same kind): all movements move to the target, the source is
     * archived and records where it went. One transaction, one audit event.
     */
    suspend fun merge(sourceId: String, targetId: String): CategoryResult = db.withTransaction {
        if (sourceId == targetId) return@withTransaction CategoryResult.Refused(CategoryError.SAME_CATEGORY)
        val source = categories.find(sourceId) ?: return@withTransaction CategoryResult.Refused(CategoryError.NOT_FOUND)
        val target = categories.find(targetId) ?: return@withTransaction CategoryResult.Refused(CategoryError.NOT_FOUND)
        if (source.kind != target.kind) return@withTransaction CategoryResult.Refused(CategoryError.KIND_MISMATCH)
        if (source.isSystemOther) return@withTransaction CategoryResult.Refused(CategoryError.PROTECTED)
        if (target.archivedAt != null) return@withTransaction CategoryResult.Refused(CategoryError.NOT_FOUND)
        db.movementDao().reassignCategory(sourceId, targetId)
        categories.markMerged(sourceId, targetId, clock.now().toEpochMilli())
        audit(sourceId, "CATEGORY_MERGED")
        CategoryResult.Ok(targetId)
    }

    private suspend fun audit(id: String, action: String) {
        db.auditEventDao().insert(
            AuditEventEntity(UUID.randomUUID().toString(), "category", id, action, null, null, clock.now().toEpochMilli()),
        )
    }

    companion object {
        val EXPENSE_ICONS = listOf("🍽️", "⛽", "🚗", "🏠", "💡", "💊", "📚", "🛍️", "🎬", "🏦", "🧾", "🐾", "👕", "✈️", "⚽", "🎁")
    }
}
