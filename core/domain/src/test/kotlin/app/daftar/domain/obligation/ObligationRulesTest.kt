package app.daftar.domain.obligation

import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ObligationRulesTest {

    private val today = LocalDate.of(2026, 10, 13)
    private fun jod(minor: Long) = Money(minor, Currency.JOD)
    private val bill = Obligation("o1", ObligationType.BILL, "Electricity", jod(45_000), "sys.expense.bills",
        today.plusDays(5), today.plusDays(5), dueRevision = 0, status = ObligationStatus.PENDING)

    private fun <T> Outcome<T, DomainError>.ok(): T = (this as Outcome.Ok).value

    // 02 §9.2: exactly the transitions in the diagram are allowed; everything else is InvalidTransition.
    @Test
    fun stateMachineAllowsOnlyTheDiagram() {
        val allowed = mapOf(
            (ObligationStatus.PENDING to ObligationEvent.POSTPONE) to ObligationStatus.POSTPONED,
            (ObligationStatus.POSTPONED to ObligationEvent.POSTPONE) to ObligationStatus.POSTPONED,
            (ObligationStatus.PENDING to ObligationEvent.PAY) to ObligationStatus.PAID,
            (ObligationStatus.POSTPONED to ObligationEvent.PAY) to ObligationStatus.PAID,
            (ObligationStatus.PENDING to ObligationEvent.CANCEL) to ObligationStatus.CANCELLED,
            (ObligationStatus.POSTPONED to ObligationEvent.CANCEL) to ObligationStatus.CANCELLED,
            (ObligationStatus.PAID to ObligationEvent.UNDO_PAYMENT) to ObligationStatus.PENDING,
        )
        for (from in ObligationStatus.entries) for (event in ObligationEvent.entries) {
            val expected = allowed[from to event]
            val actual = ObligationRules.next(from, event)
            if (expected != null) assertEquals("$from + $event", Outcome.Ok(expected), actual)
            else assertEquals("$from + $event", Outcome.Err(DomainError.InvalidTransition(from, event)), actual)
        }
    }

    // TC-OBL-03: postponing moves the date and the revision; the original date is kept.
    @Test
    fun postponeMovesDateAndRevision() {
        val p = ObligationRules.postpone(bill, today.plusDays(20), today).ok()
        assertEquals(ObligationStatus.POSTPONED, p.status)
        assertEquals(today.plusDays(20), p.dueDate)
        assertEquals(bill.originalDueDate, p.originalDueDate)
        assertEquals(1, p.dueRevision)
        assertEquals(2, ObligationRules.postpone(p, today.plusDays(30), today).ok().dueRevision)
        assertEquals(Outcome.Err(DomainError.SameDueDate), ObligationRules.postpone(bill, bill.dueDate, today))
        assertEquals(Outcome.Err(DomainError.DueDateTooFar), ObligationRules.postpone(bill, today.plusYears(11), today))
        assertEquals(Outcome.Err(DomainError.InvalidTransition(ObligationStatus.PAID, ObligationEvent.POSTPONE)),
            ObligationRules.postpone(bill.copy(status = ObligationStatus.PAID), today.plusDays(9), today))
    }

    @Test
    fun payChecksCurrencyAmountAndDate() {
        assertEquals(ObligationStatus.PAID, ObligationRules.pay(bill, jod(47_250), today, today).ok().status) // amount may differ
        assertEquals(Outcome.Err(DomainError.CurrencyMismatch(Currency.JOD, Currency.USD)),
            ObligationRules.pay(bill, Money(100, Currency.USD), today, today))
        assertEquals(Outcome.Err(DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE)), ObligationRules.pay(bill, jod(0), today, today))
        assertEquals(Outcome.Err(DomainError.InvalidAmount(AmountParser.Reason.TOO_LARGE)),
            ObligationRules.pay(bill, jod(Money.maxFor(Currency.JOD) + 1), today, today))
        assertEquals(Outcome.Err(DomainError.FutureEffectiveDate), ObligationRules.pay(bill, jod(1), today.plusDays(1), today))
        assertTrue(ObligationRules.pay(bill.copy(status = ObligationStatus.CANCELLED), jod(1), today, today) is Outcome.Err)
    }

    // Backlog acceptance: 36 installments from a total of 5000.000 JOD = 35 × 138.888 + 138.920.
    @Test
    fun splitPutsRemainderOnLastInstallment() {
        val parts = ObligationRules.splitTotal(jod(5_000_000), 36).ok()
        assertEquals(36, parts.size)
        assertTrue(parts.dropLast(1).all { it == jod(138_888) })
        assertEquals(jod(138_920), parts.last())
        assertEquals(5_000_000L, parts.sumOf { it.minor })
    }

    @Test
    fun splitAndRepeatPreserveTotalsAndLimits() {
        for (count in listOf(1, 2, 7, 12, 119, 120)) for (total in listOf(120L, 999L, 1_000_001L, 7_777_777L)) {
            val parts = ObligationRules.splitTotal(jod(total), count).ok()
            assertEquals(total, parts.sumOf { it.minor })
            assertTrue(parts.last().minor >= parts.first().minor)
        }
        assertEquals(Outcome.Err(DomainError.InvalidSeriesCount), ObligationRules.splitTotal(jod(1_000), 0))
        assertEquals(Outcome.Err(DomainError.InvalidSeriesCount), ObligationRules.splitTotal(jod(1_000), 121))
        assertEquals(Outcome.Err(DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE)), ObligationRules.splitTotal(jod(5), 6))
        assertEquals(List(3) { jod(2_500) }, ObligationRules.repeatAmount(jod(2_500), 3).ok())
        assertEquals(Outcome.Err(DomainError.InvalidSeriesCount), ObligationRules.repeatAmount(jod(2_500), 121))
        assertEquals(Outcome.Err(DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE)), ObligationRules.repeatAmount(jod(0), 3))
    }

    // Monthly dates are computed from the first date, so the 31st comes back after short months.
    @Test
    fun dueDatesDoNotDriftAtMonthEnd() {
        val monthly = ObligationRules.dueDates(LocalDate.of(2026, 1, 31), 4, SeriesFrequency.MONTHLY)
        assertEquals(listOf("2026-01-31", "2026-02-28", "2026-03-31", "2026-04-30"), monthly.map { it.toString() })
        val weekly = ObligationRules.dueDates(LocalDate.of(2026, 12, 28), 2, SeriesFrequency.WEEKLY)
        assertEquals(listOf("2026-12-28", "2027-01-04"), weekly.map { it.toString() })
    }

    @Test
    fun dueDateLimitAndPayKey() {
        assertEquals(null, ObligationRules.validateDueDate(today.minusYears(2), today)) // past is allowed (UI warns)
        assertEquals(null, ObligationRules.validateDueDate(today.plusYears(10), today))
        assertEquals(DomainError.DueDateTooFar, ObligationRules.validateDueDate(today.plusYears(10).plusDays(1), today))
        assertEquals("OBLIGATION_PAY:o1:3", obligationPayKey("o1", 3))
    }
}
