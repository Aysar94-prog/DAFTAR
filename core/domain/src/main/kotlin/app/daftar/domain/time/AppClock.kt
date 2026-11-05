package app.daftar.domain.time

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The only source of "now" for domain code (02 §14). Due dates and effective dates are local
 * dates in the device's current zone; audit timestamps are UTC instants. Never call
 * System.currentTimeMillis()/LocalDate.now() from domain code: inject this instead so tests can
 * control date, zone and clock changes.
 */
interface AppClock {
    fun now(): Instant
    fun zone(): ZoneId
    fun today(): LocalDate = now().atZone(zone()).toLocalDate()
}

/** Production clock backed by the device clock and zone. */
object SystemAppClock : AppClock {
    override fun now(): Instant = Instant.now()
    override fun zone(): ZoneId = ZoneId.systemDefault()
}
