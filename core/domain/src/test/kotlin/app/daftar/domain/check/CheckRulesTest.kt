package app.daftar.domain.check

import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class CheckRulesTest {
    private val today = LocalDate.of(2026, 10, 13)
    private fun money(n: Long) = Money(n, Currency.JOD)
    private val valid = CheckFields("00012", money(60000), today, CheckPurpose.OTHER_PAYMENT, Classification.OTHER_OUTFLOW)

    @Test fun confirmationRequiresEveryFieldAndMatchingPurpose() {
        assertNull(CheckRules.validate(valid, today))
        assertNull(CheckRules.validate(valid.copy(number = null), today))
        assertNull(CheckRules.validate(valid.copy(number = " "), today))
        val invalid = listOf(valid.copy(amount = null),
            valid.copy(dueDate = null), valid.copy(purpose = null), valid.copy(classification = null),
            valid.copy(classification = Classification.INCOME))
        invalid.forEach { assertEquals(DomainError.CheckRule(CheckFailure.INCOMPLETE), CheckRules.validate(it, today)) }
        assertTrue(CheckRules.validate(valid.copy(amount = money(0)), today) is DomainError.InvalidAmount)
        assertTrue(CheckRules.validate(valid.copy(amount = money(Money.maxFor(Currency.JOD) + 1)), today) is DomainError.InvalidAmount)
        assertEquals(DomainError.DueDateTooFar, CheckRules.validate(valid.copy(dueDate = today.plusYears(11)), today))
        assertNull(CheckRules.validate(valid.copy(dueDate = today.minusYears(1)), today))
        assertEquals(DomainError.CategoryNotAllowed, CheckRules.validate(valid.copy(categoryId = "food"), today))
        val expense = valid.copy(purpose = CheckPurpose.EXPENSE, classification = Classification.EXPENSE)
        assertEquals(DomainError.CategoryRequired, CheckRules.validate(expense, today))
        assertNull(CheckRules.validate(expense.copy(categoryId = "food"), today))
        assertNull(CheckRules.validate(valid.copy(purpose = CheckPurpose.LOAN_PRINCIPAL_REPAYMENT, classification = Classification.PRINCIPAL_OUT), today))
    }

    @Test fun everyStateEventPairIsCheckedAgainstDiagram() {
        for (state in CheckStatus.entries) for (event in CheckEvent.entries) {
            val expected = when {
                state == CheckStatus.DRAFT && event == CheckEvent.ACTIVATE -> CheckStatus.UPCOMING
                state in setOf(CheckStatus.UPCOMING, CheckStatus.POSTPONED) -> when (event) {
                    CheckEvent.POSTPONE -> CheckStatus.POSTPONED
                    CheckEvent.CANCEL -> CheckStatus.CANCELLED
                    CheckEvent.RETURN -> CheckStatus.RETURNED
                    CheckEvent.PAY -> CheckStatus.PAID
                    else -> null
                }
                state == CheckStatus.PAID && event == CheckEvent.RETURN -> CheckStatus.RETURNED
                state == CheckStatus.PAID && event == CheckEvent.CANCEL -> CheckStatus.CANCELLED
                else -> null
            }
            val result = CheckRules.next(state, event)
            if (expected == null) assertEquals(Outcome.Err(DomainError.CheckRule(CheckFailure.INVALID_TRANSITION)), result)
            else assertEquals(Outcome.Ok(expected), result)
        }
        assertEquals(Outcome.Ok(CheckStatus.POSTPONED), CheckRules.next(CheckStatus.PAID, CheckEvent.POSTPONE, paidAssumed = true))
        CheckStatus.entries.forEach {
            assertEquals(if (it in setOf(CheckStatus.UPCOMING, CheckStatus.POSTPONED)) money(60) else money(0), CheckRules.outstanding(it, money(60)))
        }
    }

    @Test fun coverageValidatesAndClipsWithoutChangingBalances() {
        val remaining = money(100); val outstanding = money(60)
        assertNull(CheckRules.link(CheckLinkType.CONTEXT, null, remaining, outstanding))
        assertTrue(CheckRules.link(CheckLinkType.CONTEXT, money(1), remaining, outstanding) is DomainError.CheckRule)
        assertTrue(CheckRules.link(CheckLinkType.COVERS, null, remaining, outstanding) is DomainError.CheckRule)
        for (n in listOf(0L, -1, 61, 101)) assertTrue(CheckRules.link(CheckLinkType.COVERS, money(n), remaining, outstanding) is DomainError.CheckRule)
        assertTrue(CheckRules.link(CheckLinkType.COVERS, money(50), money(40), outstanding) is DomainError.CheckRule)
        assertNull(CheckRules.link(CheckLinkType.COVERS, money(60), remaining, outstanding))
        assertNull(CheckRules.link(CheckLinkType.CONTEXT, null, remaining, Money(60, Currency.USD)))
        assertTrue(CheckRules.link(CheckLinkType.COVERS, money(60), remaining, Money(60, Currency.USD)) is DomainError.CurrencyMismatch)
        assertTrue(CheckRules.link(CheckLinkType.COVERS, Money(60, Currency.USD), remaining, outstanding) is DomainError.CurrencyMismatch)
        assertEquals(money(40), CheckRules.clippedOverlap(money(60), money(40), outstanding))
        assertEquals(money(0), CheckRules.clippedOverlap(money(60), remaining, money(0)))
        assertEquals(money(100), remaining)
    }
}
