package app.daftar.domain.check

import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class DueCheckRulesTest {
    private val today = LocalDate.of(2026, 10, 14)
    private val fields = CheckFields("00012", Money(60000, Currency.JOD), today,
        CheckPurpose.OTHER_PAYMENT, Classification.OTHER_OUTFLOW)
    private val candidate = DueCheckCandidate(CheckStatus.UPCOMING, true, true, fields, true, true, false, false)
    private fun result(c: DueCheckCandidate) = DueCheckRules.eligibility(c, today)

    @Test fun everyEligibilityConditionIsRequiredAndPostponedUsesCurrentDate() {
        assertEquals(DueCheckEligibility.READY, result(candidate))
        assertEquals(DueCheckEligibility.READY, result(candidate.copy(status = CheckStatus.POSTPONED,
            fields = fields.copy(dueDate = today.minusDays(5)))))
        for (c in listOf(candidate.copy(outgoing = false), candidate.copy(hasLiveSettlement = true),
            candidate.copy(autoPayCompleted = true), candidate.copy(fields = fields.copy(dueDate = today.plusDays(1))))) {
            assertEquals(DueCheckEligibility.SKIP, result(c))
        }
        for (s in listOf(CheckStatus.DRAFT, CheckStatus.PAID, CheckStatus.CANCELLED, CheckStatus.RETURNED))
            assertEquals(DueCheckEligibility.SKIP, result(candidate.copy(status = s)))
        assertNotEquals(checkAutoPayKey("check", 0), checkAutoPayKey("check", 1))
        assertEquals("CHECK_AUTO_PAY:check:0", checkAutoPayKey("check", 0))
    }

    @Test fun missingFinancialFieldsRequireRepairWithoutInventingValues() {
        assertEquals(DueCheckEligibility.READY, result(candidate.copy(fields = fields.copy(number = null))))
        assertEquals(DueCheckEligibility.READY, result(candidate.copy(fields = fields.copy(number = " "))))
        val broken = listOf(fields.copy(dueDate = null),
            fields.copy(amount = null), fields.copy(amount = Money.zero(Currency.JOD)),
            fields.copy(amount = Money(-1, Currency.JOD)), fields.copy(amount = Money(Money.maxFor(Currency.JOD) + 1, Currency.JOD)))
        broken.forEach { assertEquals(DueCheckEligibility.NEEDS_REPAIR, result(candidate.copy(fields = it))) }
        assertEquals(DueCheckEligibility.NEEDS_REPAIR, result(candidate.copy(confirmed = false)))
        assertEquals(DueCheckEligibility.NEEDS_REPAIR, result(candidate.copy(amountPrecise = false)))
        assertEquals(DueCheckEligibility.NEEDS_REPAIR, result(candidate.copy(currencyEnabled = false)))
    }

    @Test fun classificationAndCategoryNeedExplicitCorrection() {
        for (f in listOf(fields.copy(purpose = null), fields.copy(classification = null),
            fields.copy(classification = Classification.INCOME), fields.copy(categoryId = "unwanted"),
            fields.copy(purpose = CheckPurpose.EXPENSE, classification = Classification.EXPENSE))) {
            assertEquals(DueCheckEligibility.NEEDS_CLASSIFICATION, result(candidate.copy(fields = f)))
        }
        val expense = fields.copy(purpose = CheckPurpose.EXPENSE, classification = Classification.EXPENSE, categoryId = "expense")
        assertEquals(DueCheckEligibility.READY, result(candidate.copy(fields = expense)))
        assertEquals(DueCheckEligibility.NEEDS_CLASSIFICATION, result(candidate.copy(fields = expense, categoryUsable = false)))
        assertEquals(DueCheckEligibility.READY, result(candidate.copy(fields = fields.copy(
            purpose = CheckPurpose.LOAN_PRINCIPAL_REPAYMENT, classification = Classification.PRINCIPAL_OUT))))
    }
}
