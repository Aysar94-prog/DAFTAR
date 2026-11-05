package app.daftar.domain.reminder

import app.daftar.domain.money.Money
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** What a reminder is about (04 §3.8). Checks and debts join in M04-P07. */
enum class ReminderTargetType { OBLIGATION, CHECK, DEBT }

/**
 * Something with a due date the user wants to be reminded of. [scheduledOn] is the local date the
 * current [dueRevision] came into being (creation or last postponement): offsets whose fire date
 * is earlier than that are skipped — no retroactive reminders (07 §5.4).
 */
data class ReminderTarget(
    val type: ReminderTargetType,
    val id: String,
    val title: String,
    val amount: Money,
    val dueDate: LocalDate,
    val dueRevision: Int,
    val offsets: List<Int>,
    val scheduledOn: LocalDate,
)

/** The INV-27 identity of one reminder: at most one per (target, due_revision, offset). */
data class ReminderKey(val type: ReminderTargetType, val targetId: String, val dueRevision: Int, val offsetDays: Int)

data class DueReminder(val key: ReminderKey, val target: ReminderTarget, val fireDate: LocalDate)

/**
 * Reminders that are due now, split into those posted individually and those missed by more than
 * a day (grouped into one summary, TC-NTF-05). [expired] are missed reminders whose due date has
 * already passed; they are logged as cancelled so they are never considered again.
 */
data class ReminderRun(val individual: List<DueReminder>, val summary: List<DueReminder>, val expired: List<DueReminder>)

/** Pure reminder planning (07 §5): day precision at a configurable local time (default 09:00). */
object ReminderPlanner {

    val ALLOWED_OFFSETS = listOf(1, 3, 7, 14)
    val DEFAULT_TIME: LocalTime = LocalTime.of(9, 0)

    /** The local instant a reminder fires. Recomputed in the current zone, so a zone change moves it (TC-NTF-07). */
    fun fireInstant(fireDate: LocalDate, time: LocalTime, zone: ZoneId): Instant = fireDate.atTime(time).atZone(zone).toInstant()

    /** Every reminder a target should ever produce for its current revision (offsets outside 1/3/7/14 are ignored). */
    fun candidates(target: ReminderTarget): List<DueReminder> = target.offsets.distinct().filter { it in ALLOWED_OFFSETS }.sorted()
        .map { offset ->
            val fireDate = target.dueDate.minusDays(offset.toLong())
            DueReminder(ReminderKey(target.type, target.id, target.dueRevision, offset), target, fireDate)
        }
        .filterNot { it.fireDate.isBefore(target.scheduledOn) }

    /**
     * Reminders whose fire time has come and which are not in [handled] (posted or cancelled before).
     * A reminder more than a day late goes into the summary, or to [ReminderRun.expired] once the
     * due date itself has passed.
     */
    fun due(targets: List<ReminderTarget>, handled: Set<ReminderKey>, now: Instant, zone: ZoneId, time: LocalTime): ReminderRun {
        val today = now.atZone(zone).toLocalDate()
        val ready = targets.flatMap(::candidates)
            .filter { it.key !in handled && !fireInstant(it.fireDate, time, zone).isAfter(now) }
        val (expired, live) = ready.partition { it.target.dueDate.isBefore(today) }
        val (late, onTime) = live.partition { fireInstant(it.fireDate, time, zone).plusSeconds(DAY_SECONDS).isBefore(now) }
        return ReminderRun(onTime, late, expired)
    }

    /** The next future fire time among unhandled reminders, for the one-time work (07 §5.3); null if none. */
    fun nextFire(targets: List<ReminderTarget>, handled: Set<ReminderKey>, now: Instant, zone: ZoneId, time: LocalTime): Instant? =
        targets.flatMap(::candidates)
            .filter { it.key !in handled }
            .map { fireInstant(it.fireDate, time, zone) }
            .filter { it.isAfter(now) }
            .minOrNull()

    /**
     * Deterministic notification id from the INV-27 key, so re-posting replaces instead of
     * duplicating, and a postponement can cancel exactly the old notification (07 §5.4).
     * Positive and never equal to [SUMMARY_NOTIFICATION_ID].
     */
    fun notificationId(key: ReminderKey): Int {
        val h = "${key.type}:${key.targetId}:${key.dueRevision}:${key.offsetDays}".hashCode() and 0x7fffffff
        return if (h == SUMMARY_NOTIFICATION_ID) h + 1 else h
    }

    /** `reminder_offsets` bitmask (04 §3.4): bit i set = [ALLOWED_OFFSETS][i] days before. */
    fun maskOf(days: Collection<Int>): Int = ALLOWED_OFFSETS.foldIndexed(0) { i, acc, d -> if (d in days) acc or (1 shl i) else acc }

    fun offsetsOf(mask: Int): List<Int> = ALLOWED_OFFSETS.filterIndexed { i, _ -> mask and (1 shl i) != 0 }

    const val SUMMARY_NOTIFICATION_ID = 1
    private const val DAY_SECONDS = 24L * 60 * 60
}
