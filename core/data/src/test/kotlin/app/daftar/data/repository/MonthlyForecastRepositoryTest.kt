package app.daftar.data.repository

import app.daftar.domain.metrics.Period
import app.daftar.domain.metrics.ExpectedCoverage
import app.daftar.domain.metrics.ExpectedItem
import app.daftar.domain.metrics.ExpectedKind
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.schedule.IncomeFrequency
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class MonthlyForecastRepositoryTest {
    @Test fun movedOccurrenceRemainsVisibleWithoutHidingOtherOccurrencesOrRepeatingPostedOnes() {
        val config = ForecastIncomeSchedule(300_000L, currency.code, IncomeFrequency.MONTHLY,
            LocalDate.parse("2026-01-25"), 0L, LocalDate.parse("2026-10-26"), 450_000L, true)
        val items = MonthlyForecastRepository.occurrences(config, month, today, currency)
        assertEquals(listOf("2026-10-25", "2026-10-26"), items.map { it.dueDate.toString() })
        assertEquals(750_000L, items.sumOf { it.amount.minor })
        assertEquals(2, items.map { it.id }.distinct().size)
        assertEquals(emptyList<ExpectedItem>(), MonthlyForecastRepository.occurrences(config.copy(active = false), month, today, currency))
        val advanced = config.copy(anchor = LocalDate.parse("2026-10-25"), nextIndex = 1, overrideDate = null, overrideAmount = null)
        assertEquals(emptyList<ExpectedItem>(), MonthlyForecastRepository.occurrences(advanced, month, today, currency))
    }
    private val currency = Currency.JOD
    private val month = Period(LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-31"))
    private val today = LocalDate.parse("2026-10-18")

    @Test fun forecastCountsOnlyFutureOccurrencesInsideTheSelectedMonthAndAppliesOverride() {
        val config = ForecastIncomeSchedule(300_000L, currency.code, IncomeFrequency.MONTHLY,
            LocalDate.parse("2026-10-01"), 0L, LocalDate.parse("2026-10-25"), 350_000L, true)

        assertEquals(Money(350_000, currency), MonthlyForecastRepository.scheduledIncomeForPeriod(config, month, today, currency))
        assertEquals(Money.zero(currency), MonthlyForecastRepository.scheduledIncomeForPeriod(config, month, month.endInclusive, currency))
    }

    @Test fun weeklyScheduleCountsMultipleRemainingPaymentsAndDisabledScheduleCountsNone() {
        val weekly = ForecastIncomeSchedule(100_000L, currency.code, IncomeFrequency.WEEKLY,
            LocalDate.parse("2026-10-05"), 2L, null, null, true)
        val disabled = weekly.copy(active = false)

        assertEquals(Money(200_000, currency), MonthlyForecastRepository.scheduledIncomeForPeriod(weekly, month, today, currency))
        assertEquals(Money.zero(currency), MonthlyForecastRepository.scheduledIncomeForPeriod(disabled, month, today, currency))
    }

    @Test fun futureBillsAndCoveredCheckDebtAreForecastOnceAndPastOrSettledItemsAreExcluded() {
        val items = listOf(
            ExpectedItem(ExpectedKind.BILL, "bill", "Water", Money(50_000, currency), LocalDate.parse("2026-10-20")),
            ExpectedItem(ExpectedKind.CHECK, "check", "Cheque", Money(120_000, currency), LocalDate.parse("2026-10-22")),
            ExpectedItem(ExpectedKind.DEBT, "debt", "Loan", Money(100_000, currency), LocalDate.parse("2026-10-22")),
            ExpectedItem(ExpectedKind.BILL, "settled", "Paid", Money(90_000, currency), LocalDate.parse("2026-10-24"), settled = true),
            ExpectedItem(ExpectedKind.BILL, "past", "Past", Money(90_000, currency), LocalDate.parse("2026-10-10")),
        )
        val result = MonthlyForecastRepository.expectedOutflows(items,
            listOf(ExpectedCoverage("check", "debt", Money(80_000, currency))), month, today, currency)

        assertEquals(Money(50_000, currency), result.expense)
        assertEquals(Money(20_000, currency), result.principalOut)
        assertEquals(Money(120_000, currency), result.unclassifiedOut)
    }
}
