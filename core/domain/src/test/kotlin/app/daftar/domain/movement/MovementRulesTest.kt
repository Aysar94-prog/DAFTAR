package app.daftar.domain.movement

import app.daftar.domain.DomainError
import app.daftar.domain.FOOD
import app.daftar.domain.FixedClock
import app.daftar.domain.Outcome
import app.daftar.domain.SALARY
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MovementRulesTest {

    private val clock = FixedClock(LocalDate.of(2026, 10, 13))
    private fun err(m: Movement) = (MovementRules.validateNew(m, clock) as Outcome.Err).error

    @Test
    fun validMovementsPass() {
        Classification.entries.forEach { c ->
            assertTrue(c.name, MovementRules.validateNew(movement(c, 100), clock) is Outcome.Ok)
        }
    }

    // INV-01: direction must match classification.
    @Test
    fun directionMustMatchClassification() {
        val wrong = movement(Classification.EXPENSE, 100).copy(direction = Direction.IN)
        assertEquals(DomainError.IncompatibleClassification(Direction.IN, Classification.EXPENSE), err(wrong))
    }

    // INV-01: INCOME/EXPENSE need a category of the same kind; principal and OTHER_OUTFLOW take none.
    @Test
    fun categoryRules() {
        assertEquals(DomainError.CategoryRequired, err(movement(Classification.EXPENSE, 100, category = null)))
        assertEquals(DomainError.CategoryKindMismatch, err(movement(Classification.EXPENSE, 100, category = SALARY)))
        assertEquals(DomainError.CategoryKindMismatch, err(movement(Classification.INCOME, 100, category = FOOD)))
        assertEquals(DomainError.CategoryNotAllowed, err(movement(Classification.PRINCIPAL_OUT, 100, category = FOOD)))
        assertEquals(DomainError.CategoryNotAllowed, err(movement(Classification.OTHER_OUTFLOW, 100, category = FOOD)))
    }

    // INV-02: positive and within the per-record limit.
    @Test
    fun amountRules() {
        assertEquals(DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE), err(movement(Classification.EXPENSE, 0)))
        assertEquals(DomainError.InvalidAmount(AmountParser.Reason.NOT_POSITIVE), err(movement(Classification.EXPENSE, -5)))
        val tooLarge = movement(Classification.EXPENSE, Money.maxFor(Currency.JOD) + 1)
        assertEquals(DomainError.InvalidAmount(AmountParser.Reason.TOO_LARGE), err(tooLarge))
    }

    // INV-03 / DR-40: no manual movement dated in the future; today is fine.
    @Test
    fun noFutureManualMovement() {
        assertEquals(DomainError.FutureEffectiveDate, err(movement(Classification.EXPENSE, 100, date = LocalDate.of(2026, 10, 14))))
        assertTrue(MovementRules.validateNew(movement(Classification.EXPENSE, 100, date = LocalDate.of(2026, 10, 13)), clock) is Outcome.Ok)
    }

    // INV-24: assumed provenance only for check payments.
    @Test
    fun assumedProvenanceOnlyForCheckPayments() {
        assertEquals(DomainError.ProvenanceNotAllowed, err(movement(Classification.EXPENSE, 100, provenance = Provenance.AUTO_ASSUMED)))
        val check = movement(Classification.OTHER_OUTFLOW, 100, source = SourceType.CHECK_PAYMENT, provenance = Provenance.AUTO_ASSUMED)
        assertTrue(MovementRules.validateNew(check, clock) is Outcome.Ok)
    }

    // DR-20: outflow reclassification allowed; crossing IN/OUT or income<->principal is not.
    @Test
    fun reclassificationRules() {
        val other = movement(Classification.OTHER_OUTFLOW, 60)
        val asExpense = (MovementRules.reclassify(other, Classification.EXPENSE, FOOD) as Outcome.Ok).value
        assertEquals(other.amount, asExpense.amount)
        assertEquals(other.id, asExpense.id) // no second movement
        assertTrue(MovementRules.reclassify(other, Classification.PRINCIPAL_OUT, null) is Outcome.Ok)
        assertEquals(DomainError.CategoryRequired, (MovementRules.reclassify(other, Classification.EXPENSE, null) as Outcome.Err).error)
        assertEquals(DomainError.ReclassificationNotAllowed, (MovementRules.reclassify(other, Classification.INCOME, SALARY) as Outcome.Err).error)
        val income = movement(Classification.INCOME, 100)
        assertEquals(DomainError.ReclassificationNotAllowed, (MovementRules.reclassify(income, Classification.PRINCIPAL_IN, null) as Outcome.Err).error)
    }

    // INV-04: a movement is reversed at most once.
    @Test
    fun reverseOnlyOnce() {
        val reversed = (MovementRules.reverse(movement(Classification.EXPENSE, 100)) as Outcome.Ok).value
        assertTrue(reversed.reversed)
        assertEquals(DomainError.AlreadyReversed, (MovementRules.reverse(reversed) as Outcome.Err).error)
        assertEquals(DomainError.AlreadyReversed, (MovementRules.reclassify(reversed, Classification.OTHER_OUTFLOW, null) as Outcome.Err).error)
    }
}
