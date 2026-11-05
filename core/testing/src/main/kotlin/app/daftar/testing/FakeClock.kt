package app.daftar.testing

import app.daftar.domain.time.AppClock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Deterministic clock for tests: set the instant and zone, advance time, jump the device clock
 * backwards, or change timezone — the scenarios in 02 §14 and TC-TXN-12 / TC-CHK-AUTO-11.
 */
class FakeClock(
    private var instant: Instant = Instant.parse("2026-10-13T09:00:00Z"),
    private var zone: ZoneId = ZoneId.of("Asia/Amman"),
) : AppClock {

    override fun now(): Instant = instant
    override fun zone(): ZoneId = zone

    fun advanceBy(duration: Duration) {
        instant = instant.plus(duration)
    }

    /** Simulates the user moving the device clock (may go backwards). */
    fun setInstant(newInstant: Instant) {
        instant = newInstant
    }

    /** Simulates a timezone change without moving the instant. */
    fun setZone(newZone: ZoneId) {
        zone = newZone
    }

    /** Sets "now" to the given local date and time in the current zone. */
    fun setLocal(date: LocalDate, time: LocalTime = LocalTime.of(9, 0)) {
        instant = date.atTime(time).atZone(zone).toInstant()
    }
}
