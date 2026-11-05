package app.daftar.domain.schedule

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class ScheduledIncomeTest {
    @Test fun monthlyKeepsOriginalDayAfterShortMonth() {
        val anchor = LocalDate.of(2026, 1, 31)
        assertEquals(LocalDate.of(2026, 2, 28), ScheduledIncomeDates.dateAt(anchor, IncomeFrequency.MONTHLY, 1))
        assertEquals(LocalDate.of(2026, 3, 31), ScheduledIncomeDates.dateAt(anchor, IncomeFrequency.MONTHLY, 2))
        assertEquals("2026-03", ScheduledIncomeDates.occurrenceKey(anchor, IncomeFrequency.MONTHLY, 2))
    }

    @Test fun weeklyAndLeapYearlyDatesStayAnchored() {
        val monday = LocalDate.of(2026, 10, 19)
        assertEquals(LocalDate.of(2026, 11, 2), ScheduledIncomeDates.dateAt(monday, IncomeFrequency.WEEKLY, 2))
        val leapDay = LocalDate.of(2024, 2, 29)
        assertEquals(LocalDate.of(2025, 2, 28), ScheduledIncomeDates.dateAt(leapDay, IncomeFrequency.YEARLY, 1))
        assertEquals(LocalDate.of(2028, 2, 29), ScheduledIncomeDates.dateAt(leapDay, IncomeFrequency.YEARLY, 4))
    }
}
