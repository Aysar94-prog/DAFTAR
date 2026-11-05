package app.daftar.domain.metrics

import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import org.junit.Assert.assertEquals
import org.junit.Test

class MonthlyForecastTest {
    @Test fun forecastAddsToDisplayedFlowsWithoutChangingTheRecordedValues() {
        val actual = FlowTotals(Currency.JOD, Money(300_000, Currency.JOD), Money.zero(Currency.JOD),
            Money(300_000, Currency.JOD), Money(100_000, Currency.JOD), Money.zero(Currency.JOD),
            Money.zero(Currency.JOD), Money(100_000, Currency.JOD))
        val future = MonthlyForecast(Money(300_000, Currency.JOD), Money(50_000, Currency.JOD),
            Money(20_000, Currency.JOD), Money.zero(Currency.JOD))

        assertEquals(Money(300_000, Currency.JOD), actual.income)
        val projected = future.addTo(actual)
        assertEquals(Money(600_000, Currency.JOD), projected.totalIn)
        assertEquals(Money(170_000, Currency.JOD), projected.totalOut)
        assertEquals(Money(430_000, Currency.JOD), projected.netChange)
    }
}
