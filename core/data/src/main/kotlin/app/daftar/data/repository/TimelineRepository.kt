package app.daftar.data.repository

import app.daftar.data.db.AppDatabase
import app.daftar.data.db.ObligationEntity
import app.daftar.data.db.ObligationSettlementEntity
import app.daftar.data.ops.toDomain
import app.daftar.domain.metrics.ExpectedItem
import app.daftar.domain.metrics.ExpectedKind
import app.daftar.domain.metrics.SourceBadge
import app.daftar.domain.metrics.Timeline
import app.daftar.domain.metrics.TimelineBuilder
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.obligation.ObligationStatus
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import androidx.room.withTransaction
import app.daftar.domain.metrics.*

/**
 * Supplies the timeline (SCR-10) and the expected items of the calendar / agenda (SCR-12) from one
 * source (07 §6). Checks and debts add their own expected items and settlement badges in M04.
 */
class TimelineRepository(private val db: AppDatabase, private val clock: app.daftar.domain.time.AppClock? = null) {

    fun observeSchedule(): Flow<ScheduleSnapshot> = combine(listOf(
        db.movementDao().observeAll().map { Unit }, db.obligationDao().observeAll().map { Unit },
        db.obligationDao().observeActiveSettlements().map { Unit }, db.checkDao().observeAll().map { Unit },
        db.checkDao().observeActiveSettlements().map { Unit }, db.debtDao().observeAll().map { Unit },
        db.debtDao().observeActiveSettlements().map { Unit }, db.checkDao().observeLinks().map { Unit },
        db.invalidationTracker.createFlow("audit_event", emitInitialState = true).map { Unit }, ScheduleRefresh.changes.map { Unit },
    )) { Unit }.map { snapshot() }

    suspend fun snapshot(includeMovements: Boolean = true, forecastPeriod: Period? = null):ScheduleSnapshot = db.withTransaction {
        val movements = if (includeMovements) db.movementDao().all() else emptyList()
        val obligations = db.obligationDao().all()
        val obligationPayments = db.obligationDao().activeSettlements()
        val checks = db.checkDao().all()
        val checkPayments = db.checkDao().activeSettlements()
        val debts = db.debtDao().all()
        val debtPayments = db.debtDao().activeSettlements()
        val links = db.checkDao().activeLinks()
        val expected = expectedItems(obligations, obligationPayments).toMutableList()
        val today = clock?.today() ?: LocalDate.now()
        expected += MonthlyForecastRepository(db).scheduledItems(forecastPeriod ?: Period(today, today.plusYears(2)), today)
        val issues = mutableListOf<ExpectedIssue>()
        val liveChecks = checkPayments.map { it.checkId }.toSet()
        for (check in checks.filter { it.status in setOf("UPCOMING", "POSTPONED") && it.id !in liveChecks }) {
            val currency = Currency.fromCode(check.currency.orEmpty())
            val amount = if (currency != null && check.amountMinor != null && check.amountMinor > 0 && db.checkDao().amountStorageType(check.id) == "integer") Money(check.amountMinor, currency) else null
            val date = runCatching { LocalDate.parse(check.dueDate) }.getOrNull()
            if (amount == null || date == null || check.confirmedAt == null) issues += ExpectedIssue(check.id, check.checkNumber.orEmpty(), amount, date)
            else expected += ExpectedItem(ExpectedKind.CHECK, check.id, check.checkNumber.orEmpty(), amount, date,
                postponed = check.status == "POSTPONED", processingState = check.processingState)
        }
        for (debt in debts.filter { it.direction == "PAYABLE" && it.statusCached in setOf("ACTIVE", "PARTIALLY_PAID") && it.remainingCachedMinor > 0 }) {
            val date = runCatching { LocalDate.parse(debt.dueDate) }.getOrNull() ?: continue
            val currency = Currency.fromCode(debt.currency) ?: continue
            expected += ExpectedItem(ExpectedKind.DEBT, debt.id, debt.counterpartyName, Money(debt.remainingCachedMinor, currency), date)
        }
        val badges = mutableMapOf<String, MutableSet<SourceBadge>>()
        fun badge(id: String, kind: SourceBadge) { badges.getOrPut(id) { mutableSetOf() }.add(kind) }
        obligationPayments.forEach { badge(it.movementId, SourceBadge.OBLIGATION) }
        checkPayments.forEach { badge(it.movementId, SourceBadge.CHECK) }
        debtPayments.forEach { badge(it.movementId, SourceBadge.DEBT) }
        val coverage = links.filter { it.linkType == "COVERS" }.mapNotNull { link ->
            val check = expected.find { it.kind == ExpectedKind.CHECK && it.id == link.checkId } ?: return@mapNotNull null
            link.overlapAmountMinor?.let { ExpectedCoverage(link.checkId, link.debtId, Money(it, check.amount.currency)) }
        }
        ScheduleSnapshot(expected, issues, coverage, movements.map { it.toDomain() }, badges,
            drafts = checks.count { it.status == "DRAFT" }, archivedObligations = obligations.count { it.status !in setOf("PENDING", "POSTPONED") })
    }

    fun observeTimeline(today: () -> LocalDate): Flow<Timeline> = observeSchedule().map {
        TimelineBuilder.build(it.movements, it.badges, it.expected, today()).copy(issues = it.issues)
    }
    fun observeExpected(): Flow<List<ExpectedItem>> = observeSchedule().map { it.expected }

    companion object {
        /** Open obligations as expected items; a live settlement marks an item settled (INV-26). */
        fun expectedItems(obligations: List<ObligationEntity>, settlements: List<ObligationSettlementEntity>): List<ExpectedItem> {
            val settled = settlements.map { it.obligationId }.toSet()
            return obligations
                .filter { it.status == ObligationStatus.PENDING.name || it.status == ObligationStatus.POSTPONED.name }
                .mapNotNull { o ->
                    val currency = Currency.fromCode(o.currency) ?: return@mapNotNull null
                    ExpectedItem(
                        kind = if (o.type == "INSTALLMENT") ExpectedKind.INSTALLMENT else ExpectedKind.BILL,
                        id = o.id, title = o.title, amount = Money(o.expectedAmountMinor, currency),
                        dueDate = LocalDate.parse(o.dueDate), postponed = o.status == ObligationStatus.POSTPONED.name,
                        settled = o.id in settled,
                    )
                }
        }
    }
}

data class ScheduleSnapshot(val expected: List<ExpectedItem>, val issues: List<ExpectedIssue>,
    val coverage: List<ExpectedCoverage>, val movements: List<app.daftar.domain.movement.Movement>,
    val badges: Map<String, Set<SourceBadge>>, val drafts: Int, val archivedObligations: Int)
