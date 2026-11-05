package app.daftar.domain.movement

import app.daftar.domain.money.Money
import java.time.LocalDate

/** Money actually entering (`IN`) or leaving (`OUT`) the recorded balance (02 §4.1). */
enum class Direction { IN, OUT }

/**
 * What a movement means for reports (02 §4.1, ADR-005 approved 2026-10-13). Loan principal is never
 * income or expense; OTHER_OUTFLOW is the neutral "other payment — review" class.
 */
enum class Classification(val direction: Direction, val requiresCategory: Boolean) {
    INCOME(Direction.IN, requiresCategory = true),
    PRINCIPAL_IN(Direction.IN, requiresCategory = false),
    EXPENSE(Direction.OUT, requiresCategory = true),
    PRINCIPAL_OUT(Direction.OUT, requiresCategory = false),
    OTHER_OUTFLOW(Direction.OUT, requiresCategory = false),
}

enum class CategoryKind { INCOME, EXPENSE }

/** The category kind a classification needs, or null if it takes no category. */
val Classification.categoryKind: CategoryKind?
    get() = when (this) {
        Classification.INCOME -> CategoryKind.INCOME
        Classification.EXPENSE -> CategoryKind.EXPENSE
        else -> null
    }

/** Who produced the movement (02 §4.3). */
enum class Provenance { USER, AUTO_ASSUMED, USER_CONFIRMED }

enum class SourceType { MANUAL, CHECK_PAYMENT, OBLIGATION_PAYMENT, DEBT_ORIGINATION, DEBT_SETTLEMENT }

data class CategoryRef(val id: String, val kind: CategoryKind)

/**
 * A posted money movement. [reversed] is true when a reversal record exists; reversed movements
 * stay in history but contribute nothing to any total (DR-09, INV-04).
 */
data class Movement(
    val id: String,
    val direction: Direction,
    val classification: Classification,
    val category: CategoryRef?,
    val amount: Money,
    val effectiveDate: LocalDate,
    val sourceType: SourceType,
    val provenance: Provenance,
    val reversed: Boolean = false,
    val note: String? = null,
)
