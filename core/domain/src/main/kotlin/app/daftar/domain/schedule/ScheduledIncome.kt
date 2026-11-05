package app.daftar.domain.schedule

import java.time.LocalDate
import java.time.YearMonth

enum class IncomeFrequency { WEEKLY, MONTHLY, YEARLY }

/** Stable calendar recurrence: each date is derived from the original anchor, avoiding month drift. */
object ScheduledIncomeDates {
    fun dateAt(anchor: LocalDate, frequency: IncomeFrequency, index: Long): LocalDate {
        require(index >= 0)
        return when (frequency) {
            IncomeFrequency.WEEKLY -> anchor.plusWeeks(index)
            IncomeFrequency.MONTHLY -> {
                val month = YearMonth.from(anchor).plusMonths(index)
                month.atDay(minOf(anchor.dayOfMonth, month.lengthOfMonth()))
            }
            IncomeFrequency.YEARLY -> {
                val year = anchor.year + Math.toIntExact(index)
                val month = YearMonth.of(year, anchor.month)
                month.atDay(minOf(anchor.dayOfMonth, month.lengthOfMonth()))
            }
        }
    }

    fun occurrenceKey(anchor: LocalDate, frequency: IncomeFrequency, index: Long): String {
        val date = dateAt(anchor, frequency, index)
        return when (frequency) {
            IncomeFrequency.WEEKLY -> date.toString()
            IncomeFrequency.MONTHLY -> YearMonth.from(date).toString()
            IncomeFrequency.YEARLY -> date.year.toString()
        }
    }
}
