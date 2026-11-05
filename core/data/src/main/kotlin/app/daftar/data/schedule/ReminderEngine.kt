package app.daftar.data.schedule

import app.daftar.data.db.AppDatabase
import app.daftar.data.db.ReminderLogEntity
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.obligation.ObligationStatus
import app.daftar.domain.reminder.DueReminder
import app.daftar.domain.reminder.ReminderKey
import app.daftar.domain.reminder.ReminderPlanner
import app.daftar.domain.reminder.ReminderTarget
import app.daftar.domain.reminder.ReminderTargetType
import app.daftar.domain.time.AppClock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

/** Supplies reminder targets. Obligations now; checks and debts are added as sources in M04-P07. */
fun interface ReminderTargetSource {
    suspend fun activeTargets(): List<ReminderTarget>
}

/** Open obligations (PENDING / POSTPONED) with at least one reminder offset (07 §5.1). */
class ObligationReminderSource(private val db: AppDatabase, private val clock: AppClock) : ReminderTargetSource {
    override suspend fun activeTargets(): List<ReminderTarget> {
        val dao = db.obligationDao()
        return dao.all()
            .filter { it.reminderOffsets != 0 && (it.status == ObligationStatus.PENDING.name || it.status == ObligationStatus.POSTPONED.name) }
            .mapNotNull { o ->
                val currency = Currency.fromCode(o.currency) ?: return@mapNotNull null
                // The current revision began at creation, or at the latest postponement.
                val since = dao.dueDateChanges(o.id).lastOrNull { it.newRevision == o.dueRevision }?.changedAt ?: o.createdAt
                ReminderTarget(
                    type = ReminderTargetType.OBLIGATION, id = o.id, title = o.title, amount = Money(o.expectedAmountMinor, currency),
                    dueDate = LocalDate.parse(o.dueDate), dueRevision = o.dueRevision, offsets = ReminderPlanner.offsetsOf(o.reminderOffsets),
                    scheduledOn = Instant.ofEpochMilli(since).atZone(clock.zone()).toLocalDate(),
                )
            }
    }
}

/** Outgoing confirmed checks only; paid checks and live settlements cannot keep a reminder. */
class CheckReminderSource(private val db: AppDatabase, private val clock: AppClock) : ReminderTargetSource {
    override suspend fun activeTargets(): List<ReminderTarget> = db.checkDao().all().filter {
        it.status in setOf("UPCOMING", "POSTPONED") && it.direction == "OUTGOING" && it.confirmedAt != null && it.reminderOffsets != 0
    }.mapNotNull { check ->
        if (db.checkDao().liveSettlement(check.id) != null || db.checkDao().amountStorageType(check.id) != "integer") return@mapNotNull null
        val currency = Currency.fromCode(check.currency.orEmpty()) ?: return@mapNotNull null
        val minor = check.amountMinor?.takeIf { it > 0 } ?: return@mapNotNull null
        val due = runCatching { LocalDate.parse(check.dueDate) }.getOrNull() ?: return@mapNotNull null
        val changedAt = db.checkDao().dueDateChanges(check.id).lastOrNull { it.newRevision == check.dueRevision }?.changedAt
        val repairedAt = db.checkDao().repairHistory(check.id).firstOrNull { event -> runCatching {
            val before = org.json.JSONObject(event.beforeJson.orEmpty()).getInt("dueRevision")
            val after = org.json.JSONObject(event.afterJson.orEmpty()).getInt("dueRevision")
            before != after && after == check.dueRevision
        }.getOrDefault(false) }?.at
        val since = maxOf(check.confirmedAt ?: check.createdAt, changedAt ?: 0L, repairedAt ?: 0L)
        ReminderTarget(ReminderTargetType.CHECK, check.id, check.checkNumber.orEmpty(), Money(minor, currency), due,
            check.dueRevision, ReminderPlanner.offsetsOf(check.reminderOffsets), Instant.ofEpochMilli(since).atZone(clock.zone()).toLocalDate())
    }
}

/** A debt date is immutable in the current API: revision 0 is stable across partial settlements.
 * Using row.version here would send the same reminder again after every partial payment. */
class DebtReminderSource(private val db: AppDatabase, private val clock: AppClock) : ReminderTargetSource {
    override suspend fun activeTargets(): List<ReminderTarget> = db.debtDao().all().filter {
        it.statusCached in setOf("ACTIVE", "PARTIALLY_PAID") && it.remainingCachedMinor > 0 && it.reminderOffsets != 0
    }.mapNotNull { debt ->
        val due = runCatching { LocalDate.parse(debt.dueDate) }.getOrNull() ?: return@mapNotNull null
        val currency = Currency.fromCode(debt.currency) ?: return@mapNotNull null
        ReminderTarget(ReminderTargetType.DEBT, debt.id, debt.counterpartyName, Money(debt.remainingCachedMinor, currency), due,
            0, ReminderPlanner.offsetsOf(debt.reminderOffsets), Instant.ofEpochMilli(debt.createdAt).atZone(clock.zone()).toLocalDate())
    }
}

/** Posts and cancels notifications. The app implementation checks the notification permission. */
interface ReminderPoster {
    fun post(reminder: DueReminder)
    fun postSummary(reminders: List<DueReminder>)
    fun cancel(notificationId: Int)
}

/**
 * One reconciliation pass (07 §5.3), run by the worker, at app start, after data changes and after
 * time or zone changes. Each due reminder is claimed in `reminder_log` before it is posted, so
 * concurrent runs never post twice (INV-27, TC-NTF-04). Notifications of targets that were paid,
 * cancelled or postponed since are cancelled by their deterministic ids (TC-NTF-02/03).
 * Returns the next fire time to schedule, or null.
 */
class ReminderEngine(
    private val db: AppDatabase,
    private val clock: AppClock,
    private val sources: List<ReminderTargetSource>,
    private val poster: ReminderPoster,
) {
    suspend fun run(reminderTime: LocalTime = ReminderPlanner.DEFAULT_TIME): Instant? {
        val dao = db.reminderLogDao()
        val now = clock.now()
        val zone = clock.zone()
        val targets = sources.flatMap { it.activeTargets() }
        val log = dao.all()
        val handled = log.map { it.key() }.toMutableSet()
        val run = ReminderPlanner.due(targets, handled, now, zone, reminderTime)

        for (r in run.expired) if (claim(r, now, posted = false)) handled += r.key
        val individual = (run.individual).filter { claim(it, now, posted = true) }
        val summary = (run.summary).filter { claim(it, now, posted = true) }
        handled += individual.map { it.key } + summary.map { it.key }
        individual.forEach(poster::post)
        if (summary.isNotEmpty()) poster.postSummary(summary)

        // Anything still shown for a revision that is no longer active is withdrawn.
        val live = targets.map { Triple(it.type.name, it.id, it.dueRevision) }.toSet()
        for (row in dao.shown()) {
            if (Triple(row.targetType, row.targetId, row.dueRevision) !in live) {
                poster.cancel(ReminderPlanner.notificationId(row.key()))
                dao.markCancelled(row.id, now.toEpochMilli())
            }
        }
        return ReminderPlanner.nextFire(targets, handled, now, zone, reminderTime)
    }

    /** True if this run owns the reminder (first to insert its INV-27 key). */
    private suspend fun claim(r: DueReminder, now: Instant, posted: Boolean): Boolean = db.reminderLogDao().insertIgnore(
        ReminderLogEntity(
            id = UUID.randomUUID().toString(), targetType = r.key.type.name, targetId = r.key.targetId,
            dueRevision = r.key.dueRevision, offsetDays = r.key.offsetDays, fireDate = r.fireDate.toString(),
            postedAt = if (posted) now.toEpochMilli() else null, cancelledAt = if (posted) null else now.toEpochMilli(),
        ),
    ) != -1L

    private fun ReminderLogEntity.key() = ReminderKey(ReminderTargetType.valueOf(targetType), targetId, dueRevision, offsetDays)
}
