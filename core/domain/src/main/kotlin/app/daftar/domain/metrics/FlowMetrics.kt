package app.daftar.domain.metrics

import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.movement.Movement
import java.time.LocalDate
import java.time.YearMonth

/** Inclusive range of local dates; membership uses a movement's effective date (02 §6). */
data class Period(val start: LocalDate, val endInclusive: LocalDate) {
    init {
        require(!endInclusive.isBefore(start)) { "period ends before it starts" }
    }

    operator fun contains(date: LocalDate): Boolean = !date.isBefore(start) && !date.isAfter(endInclusive)

    companion object {
        fun month(ym: YearMonth) = Period(ym.atDay(1), ym.atEndOfMonth())
    }
}

/**
 * The 02 §6 metrics for one currency and period. Total money in/out are summed directly from
 * movement directions (not from the parts), so INV-09 is a real check, not a tautology.
 */
data class FlowTotals(
    val currency: Currency,
    val income: Money,
    val principalIn: Money,
    val totalIn: Money,
    val expense: Money,
    val principalOut: Money,
    val unclassifiedOut: Money,
    val totalOut: Money,
) {
    /** Net change of the recorded balance in the period (INV-08). */
    val netChange: Money get() = totalIn - totalOut
}

/**
 * Pure calculations of every 02 §6 metric (M02-P01-T03). All functions ignore reversed movements and
 * never mix currencies. The SQL aggregates in M02-P02 must equal these on the same data.
 */
object FlowMetrics {

    fun totals(movements: Iterable<Movement>, currency: Currency, period: Period): FlowTotals {
        var income = 0L; var principalIn = 0L; var totalIn = 0L
        var expense = 0L; var principalOut = 0L; var unclassified = 0L; var totalOut = 0L
        for (m in movements) {
            if (m.reversed || m.amount.currency != currency || m.effectiveDate !in period) continue
            val v = m.amount.minor
            when (m.direction) {
                Direction.IN -> totalIn = Math.addExact(totalIn, v)
                Direction.OUT -> totalOut = Math.addExact(totalOut, v)
            }
            when (m.classification) {
                Classification.INCOME -> income = Math.addExact(income, v)
                Classification.PRINCIPAL_IN -> principalIn = Math.addExact(principalIn, v)
                Classification.EXPENSE -> expense = Math.addExact(expense, v)
                Classification.PRINCIPAL_OUT -> principalOut = Math.addExact(principalOut, v)
                Classification.OTHER_OUTFLOW -> unclassified = Math.addExact(unclassified, v)
            }
        }
        fun m(x: Long) = Money(x, currency)
        return FlowTotals(currency, m(income), m(principalIn), m(totalIn), m(expense), m(principalOut), m(unclassified), m(totalOut))
    }

    /** Totals for every currency that appears in [movements] (no conversion — DR-11). */
    fun totalsByCurrency(movements: Iterable<Movement>, period: Period): Map<Currency, FlowTotals> =
        movements.map { it.amount.currency }.toSortedSet().associateWith { totals(movements, it, period) }

    /**
     * Recorded balance (02 §6): opening balance + posted IN − posted OUT, non-reversed, with
     * effective date up to and including [asOf]. The opening balance is not a movement.
     */
    fun recordedBalance(opening: Money?, movements: Iterable<Movement>, currency: Currency, asOf: LocalDate): Money {
        var total = opening?.also { require(it.currency == currency) { "opening balance currency" } }?.minor ?: 0L
        for (m in movements) {
            if (m.reversed || m.amount.currency != currency || m.effectiveDate.isAfter(asOf)) continue
            total = when (m.direction) {
                Direction.IN -> Math.addExact(total, m.amount.minor)
                Direction.OUT -> Math.subtractExact(total, m.amount.minor)
            }
        }
        return Money(total, currency)
    }
}
