package app.daftar.domain.debt

import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.CategoryKind
import app.daftar.domain.movement.CategoryRef
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.movement.Movement
import app.daftar.domain.movement.Provenance
import app.daftar.domain.movement.SourceType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DebtRulesTest {

    private val today = LocalDate.of(2026, 10, 13)
    private fun jod(minor: Long) = Money(minor, Currency.JOD)

    private fun debt(type: OriginationType, original: Long = 100_000, remaining: Long = original,
                     status: DebtStatus = DebtStatus.ACTIVE, category: String? = null) =
        Debt("d1", type, "Ali", jod(original), today, category, preExisting = false, remaining = jod(remaining), status = status)

    private fun movement(direction: Direction, classification: Classification, amount: Long, reversed: Boolean = false) = Movement(
        "m1", direction, classification,
        if (classification.requiresCategory) CategoryRef("c", if (classification == Classification.INCOME) CategoryKind.INCOME else CategoryKind.EXPENSE) else null,
        jod(amount), today, SourceType.MANUAL, Provenance.USER, reversed)

    // 02 §7.1: the table of origination types.
    @Test
    fun originationTable() {
        assertEquals(Classification.PRINCIPAL_OUT, OriginationType.CASH_LENT.origination)
        assertEquals(Classification.PRINCIPAL_IN, OriginationType.CASH_LENT.settlement)
        assertEquals(Classification.PRINCIPAL_IN, OriginationType.CASH_BORROWED.origination)
        assertEquals(Classification.PRINCIPAL_OUT, OriginationType.CASH_BORROWED.settlement)
        assertNull(OriginationType.CREDIT_SALE.origination)
        assertEquals(Classification.INCOME, OriginationType.CREDIT_SALE.settlement)
        assertEquals(Classification.EXPENSE, OriginationType.CREDIT_PURCHASE.settlement)
        assertEquals(Direction.IN, OriginationType.CASH_LENT.direction.settlementDirection)
        assertEquals(Direction.OUT, OriginationType.CREDIT_PURCHASE.direction.settlementDirection)
    }

    // INV-12 / 02 §7.4: remaining and status are derived.
    @Test
    fun remainingAndStatus() {
        val r = DebtRules.remaining(jod(100_000), listOf(jod(30_000), jod(20_000)))
        assertEquals(jod(50_000), r)
        assertEquals(DebtStatus.PARTIALLY_PAID, DebtRules.status(jod(100_000), r, manuallyClosed = false))
        assertEquals(DebtStatus.ACTIVE, DebtRules.status(jod(100_000), jod(100_000), false))
        assertEquals(DebtStatus.CLOSED, DebtRules.status(jod(100_000), jod(0), false))
        assertEquals(DebtStatus.CLOSED_MANUALLY, DebtRules.status(jod(100_000), r, true))
    }

    @Test
    fun newDebtValidation() {
        fun v(type: OriginationType, name: String = "Ali", amount: Long = 1, date: LocalDate = today, cat: Boolean = false, pre: Boolean = false) =
            DebtRules.validateNew(type, name, jod(amount), date, cat, pre, today)
        assertNull(v(OriginationType.CASH_LENT))
        assertNull(v(OriginationType.CREDIT_PURCHASE, cat = true))
        assertEquals(DomainError.CounterpartyRequired, v(OriginationType.CASH_LENT, name = " "))
        assertEquals(DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE), v(OriginationType.CASH_LENT, amount = 0))
        assertEquals(DomainError.InvalidAmount(AmountParser.Reason.TOO_LARGE), v(OriginationType.CASH_LENT, amount = Money.maxFor(Currency.JOD) + 1))
        assertEquals(DomainError.CategoryRequired, v(OriginationType.CREDIT_SALE))
        assertEquals(DomainError.CategoryNotAllowed, v(OriginationType.CASH_BORROWED, cat = true))
        assertEquals(DomainError.PreExistingOnlyForCash, v(OriginationType.CREDIT_SALE, cat = true, pre = true))
        assertEquals(DomainError.FutureEffectiveDate, v(OriginationType.CASH_LENT, date = today.plusDays(1)))
        assertNull(v(OriginationType.CASH_LENT, date = today.plusDays(1), pre = true)) // no movement, no money moved now
        assertNull(v(OriginationType.CREDIT_PURCHASE, date = today.plusDays(3), cat = true)) // credit: no movement now
    }

    // TC-DEBT-02/03/05.
    @Test
    fun settleValidation() {
        val d = debt(OriginationType.CASH_BORROWED, remaining = 40_000, status = DebtStatus.PARTIALLY_PAID)
        assertNull(DebtRules.settle(d, jod(40_000), today, today))
        assertEquals(DomainError.Overpayment, DebtRules.settle(d, jod(40_001), today, today))
        assertEquals(DomainError.CurrencyMismatch(Currency.JOD, Currency.USD), DebtRules.settle(d, Money(1, Currency.USD), today, today))
        assertEquals(DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE), DebtRules.settle(d, jod(0), today, today))
        assertEquals(DomainError.FutureEffectiveDate, DebtRules.settle(d, jod(1), today.plusDays(1), today))
        assertEquals(DomainError.DebtClosed, DebtRules.settle(d.copy(status = DebtStatus.CLOSED_MANUALLY), jod(1), today, today))
    }

    // DR-28 / TC-DEBT-06 / INV-18/19.
    @Test
    fun applyPlans() {
        val purchase = debt(OriginationType.CREDIT_PURCHASE, category = "sys.expense.food")
        val compatible = DebtRules.planApply(purchase, movement(Direction.OUT, Classification.EXPENSE, 60_000), jod(60_000), jod(0))
        assertEquals(Outcome.Ok(ApplyPlan(jod(60_000), null, null)), compatible)
        val other = DebtRules.planApply(purchase, movement(Direction.OUT, Classification.OTHER_OUTFLOW, 60_000), jod(60_000), jod(0))
        assertEquals(Outcome.Ok(ApplyPlan(jod(60_000), Classification.EXPENSE, "sys.expense.food")), other)
        val borrowed = debt(OriginationType.CASH_BORROWED)
        assertEquals(Outcome.Ok(ApplyPlan(jod(10_000), Classification.PRINCIPAL_OUT, null)),
            DebtRules.planApply(borrowed, movement(Direction.OUT, Classification.EXPENSE, 10_000), jod(10_000), jod(0)))

        assertEquals(Outcome.Err(DomainError.DirectionMismatch),
            DebtRules.planApply(borrowed, movement(Direction.IN, Classification.INCOME, 10_000), jod(10_000), jod(0)))
        val lent = debt(OriginationType.CASH_LENT)
        assertEquals(Outcome.Err(DomainError.IncompatibleClassification(Direction.IN, Classification.INCOME)),
            DebtRules.planApply(lent, movement(Direction.IN, Classification.INCOME, 10_000), jod(10_000), jod(0)))
        assertEquals(Outcome.Err(DomainError.ExceedsMovementAmount),
            DebtRules.planApply(purchase, movement(Direction.OUT, Classification.EXPENSE, 60_000), jod(30_000), jod(40_000)))
        assertEquals(Outcome.Err(DomainError.Overpayment),
            DebtRules.planApply(debt(OriginationType.CREDIT_PURCHASE, remaining = 5_000, category = "c"),
                movement(Direction.OUT, Classification.EXPENSE, 60_000), jod(6_000), jod(0)))
        assertEquals(Outcome.Err(DomainError.CurrencyMismatch(Currency.JOD, Currency.USD)),
            DebtRules.planApply(purchase, movement(Direction.OUT, Classification.EXPENSE, 60_000).copy(amount = Money(60_000, Currency.USD)), jod(1), jod(0)))
        assertEquals(Outcome.Err(DomainError.AlreadyReversed),
            DebtRules.planApply(purchase, movement(Direction.OUT, Classification.EXPENSE, 60_000, reversed = true), jod(1), jod(0)))
        assertEquals(Outcome.Err(DomainError.DebtClosed),
            DebtRules.planApply(purchase.copy(status = DebtStatus.CLOSED), movement(Direction.OUT, Classification.EXPENSE, 1), jod(1), jod(0)))
        assertEquals(Outcome.Err(DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE)),
            DebtRules.planApply(purchase, movement(Direction.OUT, Classification.EXPENSE, 60_000), jod(0), jod(0)))
    }

    @Test
    fun manualClose() {
        assertNull(DebtRules.closeManually(debt(OriginationType.CASH_LENT), "forgiven"))
        assertEquals(DomainError.ReasonRequired, DebtRules.closeManually(debt(OriginationType.CASH_LENT), " "))
        assertEquals(DomainError.DebtClosed, DebtRules.closeManually(debt(OriginationType.CASH_LENT, status = DebtStatus.CLOSED), "x"))
    }
}
