package app.daftar.domain.obligation

import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Money
import java.time.LocalDate

/** The obligation state machine (02 §9.2) and the rules around it (DR-39, 02 §9.4, 02 §14). */
object ObligationRules {

    /** Upper bound of an installment series (02 §9.4). */
    const val MAX_SERIES_COUNT = 120

    /** Due dates further than this from today are refused (02 §14). */
    const val MAX_YEARS_AHEAD = 10L

    /** The status after [event], or [DomainError.InvalidTransition] for anything not in the diagram. */
    fun next(from: ObligationStatus, event: ObligationEvent): Outcome<ObligationStatus, DomainError> {
        val to = when (event) {
            ObligationEvent.POSTPONE -> ObligationStatus.POSTPONED.takeIf { from.isOpen }
            ObligationEvent.PAY -> ObligationStatus.PAID.takeIf { from.isOpen }
            ObligationEvent.CANCEL -> ObligationStatus.CANCELLED.takeIf { from.isOpen }
            ObligationEvent.UNDO_PAYMENT -> ObligationStatus.PENDING.takeIf { from == ObligationStatus.PAID }
        }
        return to?.let { Outcome.Ok(it) } ?: Outcome.Err(DomainError.InvalidTransition(from, event))
    }

    /** Pending and postponed obligations can still be paid, postponed or cancelled. */
    val ObligationStatus.isOpen: Boolean
        get() = this == ObligationStatus.PENDING || this == ObligationStatus.POSTPONED

    fun validateAmount(amount: Money): DomainError? = when {
        !amount.isPositive -> DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE)
        amount.minor > Money.maxFor(amount.currency) -> DomainError.InvalidAmount(AmountParser.Reason.TOO_LARGE)
        else -> null
    }

    /** A due date may be in the past (shown with a warning) but not more than 10 years ahead. */
    fun validateDueDate(due: LocalDate, today: LocalDate): DomainError? =
        if (due.isAfter(today.plusYears(MAX_YEARS_AHEAD))) DomainError.DueDateTooFar else null

    /** Postponing needs an open obligation and a different, reachable date. */
    fun postpone(o: Obligation, newDate: LocalDate, today: LocalDate): Outcome<Obligation, DomainError> {
        val status = when (val r = next(o.status, ObligationEvent.POSTPONE)) {
            is Outcome.Err -> return r
            is Outcome.Ok -> r.value
        }
        if (newDate == o.dueDate) return Outcome.Err(DomainError.SameDueDate)
        validateDueDate(newDate, today)?.let { return Outcome.Err(it) }
        return Outcome.Ok(o.copy(dueDate = newDate, dueRevision = o.dueRevision + 1, status = status))
    }

    /**
     * Paying records exactly one movement for the amount actually paid (it may differ from the
     * expected amount; partial payment is out of MVP scope, 02 §9.3), in the obligation's currency,
     * dated no later than today.
     */
    fun pay(o: Obligation, paid: Money, paidOn: LocalDate, today: LocalDate): Outcome<Obligation, DomainError> {
        val status = when (val r = next(o.status, ObligationEvent.PAY)) {
            is Outcome.Err -> return r
            is Outcome.Ok -> r.value
        }
        if (paid.currency != o.expected.currency) return Outcome.Err(DomainError.CurrencyMismatch(o.expected.currency, paid.currency))
        validateAmount(paid)?.let { return Outcome.Err(it) }
        if (paidOn.isAfter(today)) return Outcome.Err(DomainError.FutureEffectiveDate)
        return Outcome.Ok(o.copy(status = status))
    }

    /**
     * Splits a series total into [count] installments in minor units; the remainder goes to the
     * last installment, deterministically (02 §9.4). 5000.000 JOD / 36 = 35 × 138.888 + 138.920.
     */
    fun splitTotal(total: Money, count: Int): Outcome<List<Money>, DomainError> {
        if (count !in 1..MAX_SERIES_COUNT) return Outcome.Err(DomainError.InvalidSeriesCount)
        validateAmount(total)?.let { return Outcome.Err(it) }
        val base = total.minor / count
        if (base <= 0) return Outcome.Err(DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE))
        val last = total.minor - base * (count - 1)
        return Outcome.Ok(List(count) { i -> Money(if (i == count - 1) last else base, total.currency) })
    }

    /** Same amount for every installment. */
    fun repeatAmount(amount: Money, count: Int): Outcome<List<Money>, DomainError> {
        if (count !in 1..MAX_SERIES_COUNT) return Outcome.Err(DomainError.InvalidSeriesCount)
        validateAmount(amount)?.let { return Outcome.Err(it) }
        return Outcome.Ok(List(count) { amount })
    }

    /**
     * Due dates of a series. Each date is computed from the first one (never from the previous),
     * so a series starting on the 31st returns to the 31st after shorter months.
     */
    fun dueDates(first: LocalDate, count: Int, frequency: SeriesFrequency): List<LocalDate> = List(count) { i ->
        when (frequency) {
            SeriesFrequency.MONTHLY -> first.plusMonths(i.toLong())
            SeriesFrequency.WEEKLY -> first.plusWeeks(i.toLong())
        }
    }
}
