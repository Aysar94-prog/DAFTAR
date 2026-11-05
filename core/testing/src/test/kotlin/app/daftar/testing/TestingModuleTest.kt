package app.daftar.testing

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class TestingModuleTest {

    @Test
    fun moduleIsPresent() {
        assertEquals("core:testing", TestingModule.NAME)
    }

    @Test
    fun fakeClockTodayFollowsZone() {
        // 22:30 UTC on Oct 13 is already Oct 14 in Amman (UTC+3).
        val clock = FakeClock(Instant.parse("2026-10-13T22:30:00Z"), ZoneId.of("Asia/Amman"))
        assertEquals(LocalDate.of(2026, 10, 14), clock.today())
        clock.setZone(ZoneId.of("UTC"))
        assertEquals(LocalDate.of(2026, 10, 13), clock.today())
    }

    @Test
    fun fakeClockCanAdvanceAndGoBackwards() {
        val clock = FakeClock()
        clock.setLocal(LocalDate.of(2026, 12, 31))
        clock.advanceBy(Duration.ofDays(1))
        assertEquals(LocalDate.of(2027, 1, 1), clock.today())
        clock.setLocal(LocalDate.of(2026, 1, 1))
        assertEquals(LocalDate.of(2026, 1, 1), clock.today())
    }
}
