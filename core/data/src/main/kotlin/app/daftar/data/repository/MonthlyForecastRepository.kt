package app.daftar.data.repository

import app.daftar.data.db.AppDatabase
import app.daftar.domain.metrics.ExpectedCoverage
import app.daftar.domain.metrics.ExpectedItem
import app.daftar.domain.metrics.ExpectedKind
import app.daftar.domain.metrics.ExpectedTotals
import app.daftar.domain.metrics.MonthlyForecast
import app.daftar.domain.metrics.Period
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.schedule.IncomeFrequency
import app.daftar.domain.schedule.ScheduledIncomeDates
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import org.json.JSONObject

/** Combines still-open expenses and scheduled income for a forecast view; never writes movements. */
class MonthlyForecastRepository(private val db: AppDatabase) {
    suspend fun forPeriod(period: Period, today: LocalDate, currency: Currency,
        expected: List<ExpectedItem>, coverage: List<ExpectedCoverage>): MonthlyForecast {
        val outflows = expectedOutflows(expected, coverage, period, today, currency)
        val income = expected.filter { !it.settled && it.kind == ExpectedKind.INCOME && it.amount.currency == currency && it.dueDate in period && it.dueDate.isAfter(today) }
            .distinctBy { it.id }.fold(0L) { sum, item -> Math.addExact(sum, item.amount.minor) }
        return MonthlyForecast(Money(income, currency), outflows.expense, outflows.principalOut, outflows.unclassifiedOut)
    }

    suspend fun scheduledItems(period: Period, today: LocalDate): List<app.daftar.domain.metrics.ExpectedItem> {
        val config = decode(db.auditEventDao().latest("scheduled_income", "salary")?.afterJson) ?: return emptyList()
        val currency = Currency.fromCode(config.currency) ?: return emptyList()
        return occurrences(config, period, today, currency)
    }

    internal data class Outflows(val expense: Money, val principalOut: Money, val unclassifiedOut: Money)

    companion object {
        internal fun expectedOutflows(expected: List<ExpectedItem>, coverage: List<ExpectedCoverage>, period: Period,
            today: LocalDate, currency: Currency): Outflows {
            var expense = 0L
            var principalOut = 0L
            var unclassifiedOut = 0L
            val open = expected.filter { !it.settled && it.amount.currency == currency && it.dueDate in period && it.dueDate.isAfter(today) }
            val coveredAmounts = ExpectedTotals.forecastAmounts(open, coverage)
            open.forEach { item ->
                val amount = coveredAmounts.getValue(item.kind to item.id).minor
                when (item.kind) {
                    ExpectedKind.BILL, ExpectedKind.INSTALLMENT -> expense = Math.addExact(expense, amount)
                    ExpectedKind.DEBT -> principalOut = Math.addExact(principalOut, amount)
                    ExpectedKind.CHECK -> unclassifiedOut = Math.addExact(unclassifiedOut, amount)
                    ExpectedKind.INCOME -> Unit
                }
            }
            return Outflows(Money(expense, currency), Money(principalOut, currency), Money(unclassifiedOut, currency))
        }

        internal fun scheduledIncomeForPeriod(json: String?, period: Period, today: LocalDate, currency: Currency): Money {
            return scheduledIncomeForPeriod(decode(json), period, today, currency)
        }

        private fun decode(json: String?): ForecastIncomeSchedule? = runCatching {
                val value = JSONObject(requireNotNull(json))
                ForecastIncomeSchedule(value.getLong("amount_minor"), value.getString("currency"), IncomeFrequency.valueOf(value.getString("frequency")),
                    LocalDate.parse(value.getString("anchor_date")), value.getLong("next_index"),
                    value.optString("override_date").takeIf { it.isNotBlank() && it != "null" }?.let(LocalDate::parse),
                    if (value.isNull("override_amount_minor")) null else value.getLong("override_amount_minor"), value.optBoolean("active", true))
            }.getOrNull()

        internal fun scheduledIncomeForPeriod(config: ForecastIncomeSchedule?, period: Period, today: LocalDate, currency: Currency): Money {
            return Money(occurrences(config, period, today, currency).filter { it.dueDate.isAfter(today) }.fold(0L) { sum, item -> Math.addExact(sum, item.amount.minor) }, currency)
        }

        internal fun occurrences(config: ForecastIncomeSchedule?, period: Period, today: LocalDate, currency: Currency): List<ExpectedItem> {
            config?.takeIf { it.active && it.currency == currency.code && it.amount > 0 && it.nextIndex >= 0 }
                ?: return emptyList()

            val roughIndex = when (config.frequency) {
                IncomeFrequency.WEEKLY -> ChronoUnit.WEEKS.between(config.anchor, period.start).coerceAtLeast(0)
                IncomeFrequency.MONTHLY -> ChronoUnit.MONTHS.between(YearMonth.from(config.anchor), YearMonth.from(period.start)).coerceAtLeast(0)
                IncomeFrequency.YEARLY -> (period.start.year - config.anchor.year).coerceAtLeast(0).toLong()
            }
            var index = maxOf(config.nextIndex, roughIndex - 1).coerceAtLeast(0)
            val result = mutableListOf<ExpectedItem>()
            fun add(index: Long, date: LocalDate, amount: Long) {
                if (date in period && !date.isBefore(today) && amount > 0) result += ExpectedItem(ExpectedKind.INCOME,
                    "salary:${ScheduledIncomeDates.occurrenceKey(config.anchor, config.frequency, index)}", "", Money(amount, currency), date)
            }
            config.overrideDate?.let { add(config.nextIndex, it, config.overrideAmount ?: config.amount) }
            var visited = 0
            while (visited++ < 1000) {
                val date = ScheduledIncomeDates.dateAt(config.anchor, config.frequency, index)
                if (date.isAfter(period.endInclusive)) break
                if (index != config.nextIndex || config.overrideDate == null)
                    add(index, date, if (index == config.nextIndex) config.overrideAmount ?: config.amount else config.amount)
                index++
            }
            return result.sortedBy { it.dueDate }
        }

    }
}

internal data class ForecastIncomeSchedule(val amount: Long, val currency: String, val frequency: IncomeFrequency, val anchor: LocalDate,
    val nextIndex: Long, val overrideDate: LocalDate?, val overrideAmount: Long?, val active: Boolean)
