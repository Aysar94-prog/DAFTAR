package app.daftar.domain.reminder

import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderPlannerTest {

    private val amman = ZoneId.of("Asia/Amman")
    private val nine = ReminderPlanner.DEFAULT_TIME
    private fun at(date: String, time: String = "10:00", zone: ZoneId = amman) =
        LocalDate.parse(date).atTime(LocalTime.parse(time)).atZone(zone).toInstant()

    private fun target(due: String, offsets: List<Int> = listOf(1, 3), rev: Int = 0, scheduledOn: String = "2026-10-01", id: String = "o1") =
        ReminderTarget(ReminderTargetType.OBLIGATION, id, "Electricity", Money(45_000, Currency.JOD), LocalDate.parse(due), rev, offsets,
            LocalDate.parse(scheduledOn))

    // TC-NTF-01: one reminder per chosen offset, at 09:00 local on due - offset.
    @Test
    fun onePerOffsetAtTheReminderTime() {
        val t = target("2026-10-20", listOf(14, 1, 3, 3, 5))
        assertEquals(listOf(1, 3, 14), ReminderPlanner.candidates(t).map { it.key.offsetDays }) // distinct, allowed only
        assertEquals(LocalDate.parse("2026-10-17"), ReminderPlanner.candidates(t)[1].fireDate)

        val early = ReminderPlanner.due(listOf(t), emptySet(), at("2026-10-17", "08:59"), amman, nine)
        assertTrue((early.individual + early.summary).none { it.key.offsetDays == 3 }) // not before 09:00
        val run = ReminderPlanner.due(listOf(t), emptySet(), at("2026-10-17", "09:00"), amman, nine)
        assertEquals(listOf(3), run.individual.map { it.key.offsetDays })
        assertEquals(listOf(14), run.summary.map { it.key.offsetDays }) // 14 days before was missed long ago -> summary
        assertTrue(run.expired.isEmpty())
    }

    // TC-NTF-04 / INV-27: handled keys are never due again.
    @Test
    fun handledRemindersAreNotRepeated() {
        val t = target("2026-10-20")
        val first = ReminderPlanner.due(listOf(t), emptySet(), at("2026-10-19", "09:30"), amman, nine)
        assertEquals(listOf(1), first.individual.map { it.key.offsetDays })
        assertEquals(listOf(3), first.summary.map { it.key.offsetDays })
        val handled = (first.individual + first.summary).map { it.key }.toSet()
        val again = ReminderPlanner.due(listOf(t), handled, at("2026-10-19", "18:00"), amman, nine)
        assertTrue(again.individual.isEmpty() && again.summary.isEmpty())
    }

    // TC-NTF-03: a postponement is a new revision with new keys and new dates.
    @Test
    fun postponementPlansNewRevision() {
        val old = target("2026-10-20", rev = 0)
        val handled = ReminderPlanner.due(listOf(old), emptySet(), at("2026-10-19", "09:30"), amman, nine).individual.map { it.key }.toSet()
        val postponed = target("2026-10-30", rev = 1, scheduledOn = "2026-10-19")
        val next = ReminderPlanner.nextFire(listOf(postponed), handled, at("2026-10-19", "09:30"), amman, nine)
        assertEquals(at("2026-10-27", "09:00"), next) // 3 days before the new date
        assertTrue(ReminderPlanner.candidates(postponed).all { it.key.dueRevision == 1 })
    }

    // 07 §5.4: offsets already in the past when the revision was created are skipped.
    @Test
    fun noRetroactiveReminders() {
        val t = target("2026-10-14", offsets = listOf(1, 3, 7), scheduledOn = "2026-10-13")
        assertEquals(listOf(1), ReminderPlanner.candidates(t).map { it.key.offsetDays })
    }

    // TC-NTF-05: missed reminders (worker did not run) become one summary; past-due ones expire.
    @Test
    fun missedRemindersSummaryAndExpiry() {
        val a = target("2026-10-25", offsets = listOf(7), id = "a")
        val b = target("2026-10-26", offsets = listOf(7), id = "b")
        val gone = target("2026-10-15", offsets = listOf(3), id = "gone")
        val run = ReminderPlanner.due(listOf(a, b, gone), emptySet(), at("2026-10-22", "12:00"), amman, nine)
        assertEquals(setOf("a", "b"), run.summary.map { it.key.targetId }.toSet())
        assertEquals(listOf("gone"), run.expired.map { it.key.targetId })
        assertTrue(run.individual.isEmpty())
    }

    // TC-NTF-07: stored dates never change; fire instants follow the current zone.
    @Test
    fun zoneChangeMovesFireInstantNotDates() {
        val t = target("2026-10-20", offsets = listOf(1))
        val dubai = ZoneId.of("Asia/Dubai")
        val inAmman = ReminderPlanner.nextFire(listOf(t), emptySet(), at("2026-10-15"), amman, nine)
        val inDubai = ReminderPlanner.nextFire(listOf(t), emptySet(), at("2026-10-15"), dubai, nine)
        assertEquals(at("2026-10-19", "09:00", amman), inAmman)
        assertEquals(at("2026-10-19", "09:00", dubai), inDubai)
        assertNotEquals(inAmman, inDubai)
        assertEquals(LocalDate.parse("2026-10-19"), ReminderPlanner.candidates(t).single().fireDate)
    }

    @Test
    fun nextFireAndIdsAreStable() {
        assertNull(ReminderPlanner.nextFire(listOf(target("2026-10-20", offsets = emptyList())), emptySet(), at("2026-10-01"), amman, nine))
        assertEquals(at("2026-10-06", "07:30"),
            ReminderPlanner.nextFire(listOf(target("2026-10-20", offsets = listOf(14))), emptySet(), at("2026-10-01"), amman, LocalTime.of(7, 30)))
        val k = ReminderKey(ReminderTargetType.OBLIGATION, "o1", 2, 3)
        assertEquals(ReminderPlanner.notificationId(k), ReminderPlanner.notificationId(k.copy()))
        assertNotEquals(ReminderPlanner.notificationId(k), ReminderPlanner.notificationId(k.copy(dueRevision = 3)))
        assertTrue(ReminderPlanner.notificationId(k) > 0)
        assertNotEquals(ReminderPlanner.SUMMARY_NOTIFICATION_ID, ReminderPlanner.notificationId(k))
    }
}
