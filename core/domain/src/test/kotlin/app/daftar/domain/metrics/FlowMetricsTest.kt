package app.daftar.domain.metrics

import app.daftar.domain.FOOD
import app.daftar.domain.Outcome
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Classification.EXPENSE
import app.daftar.domain.movement.Classification.INCOME
import app.daftar.domain.movement.Classification.OTHER_OUTFLOW
import app.daftar.domain.movement.Classification.PRINCIPAL_IN
import app.daftar.domain.movement.Classification.PRINCIPAL_OUT
import app.daftar.domain.movement.Movement
import app.daftar.domain.movement.MovementRules
import java.time.LocalDate
import java.time.YearMonth
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class FlowMetricsTest {

    private val october = Period.month(YearMonth.of(2026, 10))
    private val jod = Currency.JOD
    private fun j(minor: Long) = Money(minor, jod)

    /** The five numeric columns of 02 §18 for a scenario, before -> after. */
    private data class Columns(val balance: Long, val income: Long, val totalIn: Long, val expense: Long, val totalOut: Long)

    private fun columns(ms: List<Movement>): Columns {
        val t = FlowMetrics.totals(ms, jod, october)
        val b = FlowMetrics.recordedBalance(null, ms, jod, october.endInclusive)
        return Columns(b.minor, t.income.minor, t.totalIn.minor, t.expense.minor, t.totalOut.minor)
    }

    private fun delta(before: List<Movement>, after: List<Movement>): Columns {
        val a = columns(before); val b = columns(after)
        return Columns(b.balance - a.balance, b.income - a.income, b.totalIn - a.totalIn, b.expense - a.expense, b.totalOut - a.totalOut)
    }

    // AE-01: lend 100 cash, receive 100 principal back -> balance 0, income 0, in +100, expense 0, out +100.
    @Test
    fun ae01LendThenCollect() {
        val s = listOf(movement(PRINCIPAL_OUT, 100_000), movement(PRINCIPAL_IN, 100_000))
        assertEquals(Columns(0, 0, 100_000, 0, 100_000), delta(emptyList(), s))
    }

    // AE-02: borrow 100 cash, repay 100 principal -> balance 0, income 0, in +100, expense 0, out +100.
    @Test
    fun ae02BorrowThenRepay() {
        val s = listOf(movement(PRINCIPAL_IN, 100_000), movement(PRINCIPAL_OUT, 100_000))
        assertEquals(Columns(0, 0, 100_000, 0, 100_000), delta(emptyList(), s))
    }

    // AE-03: credit purchase 100 (no movement), settled once -> balance −100, expense +100, out +100.
    @Test
    fun ae03CreditPurchaseSettledOnce() {
        val s = listOf(movement(EXPENSE, 100_000))
        assertEquals(Columns(-100_000, 0, 0, 100_000, 100_000), delta(emptyList(), s))
    }

    // AE-08: reclassify a 60 OTHER_OUTFLOW payment to Expense -> only expense +60; balance and total out unchanged.
    @Test
    fun ae08ReclassificationMovesBetweenComponentsOnly() {
        val other = movement(OTHER_OUTFLOW, 60_000)
        val reclassified = (MovementRules.reclassify(other, EXPENSE, FOOD) as Outcome.Ok).value
        assertEquals(Columns(0, 0, 0, 60_000, 0), delta(listOf(other), listOf(reclassified)))
    }

    @Test
    fun reversedMovementsContributeNothing() {
        val s = listOf(movement(EXPENSE, 50_000), movement(INCOME, 70_000, reversed = true))
        val t = FlowMetrics.totals(s, jod, october)
        assertEquals(j(0), t.income)
        assertEquals(j(50_000), t.expense)
        assertEquals(j(-50_000), FlowMetrics.recordedBalance(null, s, jod, october.endInclusive))
    }

    @Test
    fun periodAndCurrencyBoundaries() {
        val s = listOf(
            movement(EXPENSE, 1, date = LocalDate.of(2026, 9, 30)),
            movement(EXPENSE, 10, date = LocalDate.of(2026, 10, 1)),
            movement(EXPENSE, 100, date = LocalDate.of(2026, 10, 31)),
            movement(EXPENSE, 1_000, date = LocalDate.of(2026, 11, 1)),
            movement(EXPENSE, 5, currency = Currency.USD),
        )
        assertEquals(j(110), FlowMetrics.totals(s, jod, october).expense)
        assertEquals(setOf(Currency.JOD, Currency.USD), FlowMetrics.totalsByCurrency(s, october).keys)
        assertEquals(Money(5, Currency.USD), FlowMetrics.totalsByCurrency(s, october).getValue(Currency.USD).expense)
        // Balance as of Oct 31 includes September, excludes November.
        assertEquals(j(-111), FlowMetrics.recordedBalance(null, s, jod, LocalDate.of(2026, 10, 31)))
        assertEquals(j(1_000 - 111), FlowMetrics.recordedBalance(j(1_000), s, jod, LocalDate.of(2026, 10, 31)))
    }

    private fun randomLedger(rnd: Random): List<Movement> = List(rnd.nextInt(0, 60)) {
        val c = Classification.entries[rnd.nextInt(Classification.entries.size)]
        movement(
            classification = c,
            amountMinor = rnd.nextLong(1, 5_000_000),
            date = LocalDate.of(2026, 9, 1).plusDays(rnd.nextLong(0, 90)),
            reversed = rnd.nextInt(10) == 0,
        )
    }

    // INV-06 / INV-08 / INV-09 / INV-10 over 1,000 random ledgers.
    @Test
    fun invariantsHoldForRandomLedgers() {
        val rnd = Random(2026)
        repeat(1_000) { run ->
            val ledger = randomLedger(rnd)
            val opening = j(rnd.nextLong(-1_000_000, 1_000_000))
            val t = FlowMetrics.totals(ledger, jod, october)

            // INV-09: the three outflow components add up to total money out; inflow parts to total in.
            assertEquals("run $run", t.totalOut, t.expense + t.principalOut + t.unclassifiedOut)
            assertEquals("run $run", t.totalIn, t.income + t.principalIn)

            // INV-07: income counts INCOME only; principal never leaks into income or expense.
            val live = ledger.filter { !it.reversed && it.effectiveDate in october }
            assertEquals(live.filter { it.classification == INCOME }.sumOf { it.amount.minor }, t.income.minor)
            assertEquals(live.filter { it.classification == EXPENSE }.sumOf { it.amount.minor }, t.expense.minor)

            // INV-06: balance = opening + IN − OUT (non-reversed, up to asOf).
            val asOf = october.endInclusive
            val expected = opening.minor + ledger.filter { !it.reversed && !it.effectiveDate.isAfter(asOf) }
                .sumOf { if (it.direction == app.daftar.domain.movement.Direction.IN) it.amount.minor else -it.amount.minor }
            assertEquals(j(expected), FlowMetrics.recordedBalance(opening, ledger, jod, asOf))

            // INV-08: balance change over the period = total in − total out.
            val before = FlowMetrics.recordedBalance(opening, ledger, jod, october.start.minusDays(1))
            val after = FlowMetrics.recordedBalance(opening, ledger, jod, october.endInclusive)
            assertEquals("run $run", after - before, t.netChange)

            // INV-10: reclassifying any live outflow changes neither balance nor total money out.
            val target = ledger.indexOfFirst { !it.reversed && it.direction == app.daftar.domain.movement.Direction.OUT }
            if (target >= 0) {
                val to = listOf(EXPENSE, PRINCIPAL_OUT, OTHER_OUTFLOW).random(rnd)
                val updated = (MovementRules.reclassify(ledger[target], to, if (to == EXPENSE) FOOD else null) as Outcome.Ok).value
                val ledger2 = ledger.toMutableList().also { it[target] = updated }
                val t2 = FlowMetrics.totals(ledger2, jod, october)
                assertEquals(t.totalOut, t2.totalOut)
                assertEquals(t.totalIn, t2.totalIn)
                assertEquals(FlowMetrics.recordedBalance(opening, ledger, jod, asOf), FlowMetrics.recordedBalance(opening, ledger2, jod, asOf))
            }
        }
    }
}
