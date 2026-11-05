package app.daftar.domain.debt

import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.movement.Movement
import java.time.LocalDate

/** Owed to me (RECEIVABLE) or owed by me (PAYABLE). Settlements move money IN or OUT respectively. */
enum class DebtDirection(val settlementDirection: Direction) {
    RECEIVABLE(Direction.IN),
    PAYABLE(Direction.OUT),
}

/**
 * 02 §7.1: how a debt began fixes its direction, the movement created with it (cash loans only)
 * and how every settlement is classified. Loan principal is never income or expense (ADR-005).
 */
enum class OriginationType(
    val direction: DebtDirection,
    /** Classification of the origination movement; null = no movement (credit sale / purchase). */
    val origination: Classification?,
    val settlement: Classification,
) {
    CASH_LENT(DebtDirection.RECEIVABLE, Classification.PRINCIPAL_OUT, Classification.PRINCIPAL_IN),
    CASH_BORROWED(DebtDirection.PAYABLE, Classification.PRINCIPAL_IN, Classification.PRINCIPAL_OUT),
    CREDIT_SALE(DebtDirection.RECEIVABLE, null, Classification.INCOME),
    CREDIT_PURCHASE(DebtDirection.PAYABLE, null, Classification.EXPENSE),
    ;

    val isCash: Boolean get() = origination != null

    /** Credit debts settle as income / expense and need a category of that kind; cash debts take none. */
    val needsCategory: Boolean get() = settlement.requiresCategory
}

enum class DebtStatus { ACTIVE, PARTIALLY_PAID, CLOSED, CLOSED_MANUALLY }

data class Debt(
    val id: String,
    val origination: OriginationType,
    val counterparty: String,
    val original: Money,
    val debtDate: LocalDate,
    val categoryId: String?,
    val preExisting: Boolean,
    val remaining: Money,
    val status: DebtStatus,
) {
    val direction: DebtDirection get() = origination.direction
    val isClosed: Boolean get() = status == DebtStatus.CLOSED || status == DebtStatus.CLOSED_MANUALLY
}

/**
 * Applying an existing movement to a debt (DR-28). [reclassifyTo] is set when the movement's
 * classification must change for the totals to stay right; the user must confirm it.
 */
data class ApplyPlan(val amount: Money, val reclassifyTo: Classification?, val categoryId: String?)

/** Debt rules (02 §7, INV-11/12/17/18/19, DR-24..29). */
object DebtRules {

    /** 02 §7.4: remaining = original − Σ live settlements; never derived from checks or coverage (DR-29). */
    fun remaining(original: Money, liveSettlements: List<Money>): Money =
        liveSettlements.fold(original) { acc, s -> acc - s }

    /** Status follows the remaining amount; a manual close (OQ-07) stays manual and keeps the computed remaining. */
    fun status(original: Money, remaining: Money, manuallyClosed: Boolean): DebtStatus = when {
        manuallyClosed -> DebtStatus.CLOSED_MANUALLY
        remaining.isZero -> DebtStatus.CLOSED
        remaining == original -> DebtStatus.ACTIVE
        else -> DebtStatus.PARTIALLY_PAID
    }

    /**
     * A new debt: positive amount within limits, a counterparty, a category exactly when the
     * settlement classification needs one, and — when a cash loan moves money now (not
     * pre-existing, DR-24) — a date no later than today, since that movement is real money.
     */
    fun validateNew(
        origination: OriginationType,
        counterparty: String,
        original: Money,
        debtDate: LocalDate,
        hasCategory: Boolean,
        preExisting: Boolean,
        today: LocalDate,
    ): DomainError? = when {
        counterparty.isBlank() -> DomainError.CounterpartyRequired
        !original.isPositive -> DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE)
        original.minor > Money.maxFor(original.currency) -> DomainError.InvalidAmount(AmountParser.Reason.TOO_LARGE)
        origination.needsCategory && !hasCategory -> DomainError.CategoryRequired
        !origination.needsCategory && hasCategory -> DomainError.CategoryNotAllowed
        preExisting && !origination.isCash -> DomainError.PreExistingOnlyForCash
        origination.isCash && !preExisting && debtDate.isAfter(today) -> DomainError.FutureEffectiveDate
        else -> null
    }

    /** SettleDebt (TC-DEBT-02/03/05): partial allowed; no overpayment; same currency; open debts only. */
    fun settle(debt: Debt, amount: Money, paidOn: LocalDate, today: LocalDate): DomainError? = when {
        debt.isClosed -> DomainError.DebtClosed
        amount.currency != debt.original.currency -> DomainError.CurrencyMismatch(debt.original.currency, amount.currency)
        !amount.isPositive -> DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE)
        amount > debt.remaining -> DomainError.Overpayment
        paidOn.isAfter(today) -> DomainError.FutureEffectiveDate
        else -> null
    }

    /**
     * ApplyMovementToDebt (DR-28, INV-17/18/19). [alreadyApplied] is what other live settlements
     * already take from this movement. Outflows with another outflow class can be reclassified to
     * the debt's settlement class (DR-20); anything else incompatible is refused.
     */
    fun planApply(debt: Debt, movement: Movement, amount: Money, alreadyApplied: Money): Outcome<ApplyPlan, DomainError> {
        val error = when {
            debt.isClosed -> DomainError.DebtClosed
            movement.reversed -> DomainError.AlreadyReversed
            movement.amount.currency != debt.original.currency -> DomainError.CurrencyMismatch(debt.original.currency, movement.amount.currency)
            amount.currency != debt.original.currency -> DomainError.CurrencyMismatch(debt.original.currency, amount.currency)
            movement.direction != debt.direction.settlementDirection -> DomainError.DirectionMismatch
            !amount.isPositive -> DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE)
            amount > debt.remaining -> DomainError.Overpayment
            alreadyApplied + amount > movement.amount -> DomainError.ExceedsMovementAmount
            else -> null
        }
        if (error != null) return Outcome.Err(error)
        val target = debt.origination.settlement
        if (movement.classification == target) return Outcome.Ok(ApplyPlan(amount, reclassifyTo = null, categoryId = null))
        // Only outflow classes can be swapped (DR-20); an inflow with the wrong meaning is refused.
        val swappable = movement.direction == Direction.OUT && target.direction == Direction.OUT
        if (!swappable) return Outcome.Err(DomainError.IncompatibleClassification(movement.direction, movement.classification))
        return Outcome.Ok(ApplyPlan(amount, reclassifyTo = target, categoryId = if (target.requiresCategory) debt.categoryId else null))
    }

    /** Manual close with a reason (OQ-07): no movement, no change to income or expense. */
    fun closeManually(debt: Debt, reason: String): DomainError? = when {
        debt.isClosed -> DomainError.DebtClosed
        reason.isBlank() -> DomainError.ReasonRequired
        else -> null
    }
}
