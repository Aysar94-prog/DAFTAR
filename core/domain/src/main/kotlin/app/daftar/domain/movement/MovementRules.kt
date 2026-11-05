package app.daftar.domain.movement

import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Money
import app.daftar.domain.time.AppClock

/**
 * Validation for movements (INV-01..INV-04, DR-20, DR-40). The database adds triggers as a second
 * line of defence (04 §1), but these rules are the primary enforcement.
 */
object MovementRules {

    /** Validates a movement about to be posted. Returns it unchanged on success. */
    fun validateNew(m: Movement, clock: AppClock): Outcome<Movement, DomainError> {
        shapeError(m)?.let { return Outcome.Err(it) }
        // DR-40 / INV-03: manual money cannot be dated in the future; future money is an obligation or check.
        if (m.sourceType == SourceType.MANUAL && m.effectiveDate.isAfter(clock.today())) {
            return Outcome.Err(DomainError.FutureEffectiveDate)
        }
        if (m.reversed) return Outcome.Err(DomainError.AlreadyReversed)
        return Outcome.Ok(m)
    }

    /**
     * INV-01/02 and provenance: direction matches classification; INCOME/EXPENSE carry a category
     * of the same kind, others carry none; amount positive and within the per-record limit;
     * AUTO_ASSUMED / USER_CONFIRMED only for check payments (INV-24).
     */
    fun shapeError(m: Movement): DomainError? = when {
        m.classification.direction != m.direction ->
            DomainError.IncompatibleClassification(m.direction, m.classification)
        m.classification.requiresCategory && m.category == null -> DomainError.CategoryRequired
        !m.classification.requiresCategory && m.category != null -> DomainError.CategoryNotAllowed
        m.category != null && m.category.kind != m.classification.categoryKind -> DomainError.CategoryKindMismatch
        !m.amount.isPositive -> DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE)
        m.amount.minor > Money.maxFor(m.amount.currency) -> DomainError.InvalidAmount(AmountParser.Reason.TOO_LARGE)
        m.provenance != Provenance.USER && m.sourceType != SourceType.CHECK_PAYMENT -> DomainError.ProvenanceNotAllowed
        else -> null
    }

    /**
     * Reclassification (DR-20): only between the outflow classes EXPENSE / PRINCIPAL_OUT /
     * OTHER_OUTFLOW, or between INCOME categories. It changes report components, never the
     * amount, direction, date or balance, and creates no second movement.
     */
    fun reclassify(m: Movement, to: Classification, category: CategoryRef?): Outcome<Movement, DomainError> {
        if (m.reversed) return Outcome.Err(DomainError.AlreadyReversed)
        val outflowSwap = m.direction == Direction.OUT && to.direction == Direction.OUT
        val incomeRecategorize = m.classification == Classification.INCOME && to == Classification.INCOME
        if (!outflowSwap && !incomeRecategorize) return Outcome.Err(DomainError.ReclassificationNotAllowed)
        val updated = m.copy(classification = to, category = category)
        return shapeError(updated)?.let { Outcome.Err(it) } ?: Outcome.Ok(updated)
    }

    /** Marks a movement reversed (INV-04: at most once). The original row is kept for history. */
    fun reverse(m: Movement): Outcome<Movement, DomainError> =
        if (m.reversed) Outcome.Err(DomainError.AlreadyReversed) else Outcome.Ok(m.copy(reversed = true))
}
