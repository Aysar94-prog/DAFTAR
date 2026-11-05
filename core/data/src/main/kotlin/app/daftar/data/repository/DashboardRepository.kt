package app.daftar.data.repository

import androidx.room.withTransaction
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.CategoryEntity
import app.daftar.data.db.CheckEntity
import app.daftar.data.db.DebtCheckLinkEntity
import app.daftar.data.db.DebtSettlementEntity
import app.daftar.data.ops.toDomain
import app.daftar.domain.debt.DebtDirection
import app.daftar.domain.metrics.ComputePeriodSummary
import app.daftar.domain.metrics.DashboardBuilder
import app.daftar.domain.metrics.DashboardHorizon
import app.daftar.domain.metrics.DashboardMetrics
import app.daftar.domain.metrics.DebtReportItem
import app.daftar.domain.metrics.ExpectedIssue
import app.daftar.domain.metrics.FlowMetrics
import app.daftar.domain.metrics.Period
import app.daftar.domain.metrics.PeriodSummary
import app.daftar.domain.metrics.MonthlyForecast
import app.daftar.domain.metrics.ReviewPaymentInput
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Movement
import app.daftar.domain.time.AppClock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/**
 * One consistent read of everything the dashboard shows (05 SCR-05, FR-DASH-01..09). The whole
 * snapshot is built in a single transaction so the month summary, the schedule and the debts can
 * never disagree (TC-DASH-01).
 */
data class DashboardSnapshot(
    val today: LocalDate,
    val horizon: DashboardHorizon,
    val horizonEnd: LocalDate,
    /** Opening balance plus this month's net movements per currency, default currency first. */
    val balances: List<Money>,
    /** This month's net movement without the opening balance, per currency. */
    val monthNet: List<Money>,
    /** Current-month summary per currency; the UI picks the selected one. */
    val summaries: Map<Currency, PeriodSummary>,
    val metrics: DashboardMetrics,
    val categories: List<CategoryEntity>,
    val issues: List<ExpectedIssue>,
    /** Up to five most recent non-reversed movements, already newest first ([MovementDao.all] order). */
    val recent: List<Movement>,
    /** False only for a fresh database: shows the SCR-05 empty state. */
    val hasAnyData: Boolean,
    val monthlyForecasts: Map<Currency, MonthlyForecast> = emptyMap(),
) {
    val defaultCurrency: Currency get() = balances.firstOrNull()?.currency ?: summaries.keys.firstOrNull() ?: Currency.JOD

    fun balance(currency: Currency): Money = balances.find { it.currency == currency } ?: Money.zero(currency)

    fun monthNet(currency: Currency): Money = monthNet.find { it.currency == currency } ?: Money.zero(currency)

    fun summary(currency: Currency): PeriodSummary =
        summaries[currency] ?: ComputePeriodSummary.fromTotals(FlowMetrics.totals(emptyList(), currency, Period.month(YearMonth.from(today))), emptyList(), Period.month(YearMonth.from(today)))

    fun monthlyForecast(currency: Currency): MonthlyForecast = monthlyForecasts[currency] ?: MonthlyForecast.empty(currency)

    /** Other enabled currencies for the "عملات أخرى" link; empty when only the default exists. */
    fun otherCurrencies(default: Currency): List<Money> = balances.filter { it.currency != default }
}

/**
 * The read side of the dashboard (03 UC-25 `ComputeDashboard`). All aggregates are per currency and
 * nothing is converted (DR-11/DR-22); numbers come from the same SQL aggregates as the reports.
 */
class DashboardRepository(private val db: AppDatabase, private val clock: AppClock) {

    private val ledger = LedgerRepository(db)
    private val timeline = TimelineRepository(db, clock)

    fun observe(horizon: DashboardHorizon): Flow<DashboardSnapshot> = combine(
        db.invalidationTracker.createFlow(
            "money_movement", "movement_reversal", "obligation", "obligation_settlement",
            "check_instrument", "check_settlement", "debt_check_link", "debt", "debt_settlement",
            "user_currency", "opening_balance", "category", "audit_event", emitInitialState = true,
        ),
        ScheduleRefresh.changes,
    ) { _, _ -> Unit }.map { snapshot(clock.today(), horizon) }

    suspend fun snapshot(today: LocalDate = clock.today(), horizon: DashboardHorizon = DashboardHorizon.MONTH_END): DashboardSnapshot =
        db.withTransaction {
            val schedule = timeline.snapshot(includeMovements = false)
            val period = Period.month(YearMonth.from(today))
            val movements = db.movementDao().dashboardRows(period.start.toString(), period.endInclusive.toString()).map { it.toDomain() }
            val currencyRows = db.currencyDao().all()
            val default = currencyRows.firstOrNull { it.isDefault }?.let { Currency.fromCode(it.code) }
                ?: currencyRows.mapNotNull { Currency.fromCode(it.code) }.firstOrNull()
            // The same SQL aggregates the ledger and the reports expose, so TC-DASH-01 cannot drift.
            val totals = ledger.totals(Period(period.start, today))
            val openingByCode = db.openingBalanceDao().all().associate { it.currency to it.amountMinor }
            val currencies = (currencyRows.mapNotNull { Currency.fromCode(it.code) } + totals.keys).toSortedSet()
            val monthNet = currencies.associateWith { currency ->
                val flow = totals[currency]
                Money(Math.subtractExact(flow?.totalIn?.minor ?: 0L, flow?.totalOut?.minor ?: 0L), currency)
            }
            val balances = currencies.associateWith { currency ->
                Money(Math.addExact(openingByCode[currency.code] ?: 0L, monthNet.getValue(currency).minor), currency)
            }
            val summaries = (balances.keys + totals.keys).toSortedSet().associateWith { currency ->
                ComputePeriodSummary.fromTotals(
                    totals[currency] ?: FlowMetrics.totals(emptyList(), currency, period), movements.filter { !it.effectiveDate.isAfter(today) }, period,
                )
            }
            val forecastReader = MonthlyForecastRepository(db)
            val monthlyForecasts = currencies.associateWith { currency ->
                forecastReader.forPeriod(period, today, currency, schedule.expected, schedule.coverage)
            }
            val debts = openDebts()
            val checks = db.checkDao().all()
            val checkPayments = db.checkDao().activeSettlements()
            val links = db.checkDao().activeLinks()
            val debtSettlements = db.debtDao().activeSettlements()
            val payments = reviewPayments(checks, checkPayments.associate { it.checkId to it.movementId }, movements, links, debts, debtSettlements)
            val paidMovementIds = payments.map { it.movement.id }.toSet()
            val otherUnclassified = movements.filter {
                !it.reversed && it.classification == Classification.OTHER_OUTFLOW && it.id !in paidMovementIds
            }
            val review = DashboardBuilder.reviewCard(
                payments = payments,
                otherUnclassified = otherUnclassified,
                repairs = checks.count { it.processingState in REPAIR_STATES && it.status in ACTIVE_CHECK_STATES },
                draftDates = checks.filter { it.status == "DRAFT" }.map { draftDate(it) }.sorted(),
                today = today,
            )
            val metrics = DashboardBuilder.build(today, horizon, balances, schedule.expected, schedule.coverage, debts, review)
            val ordered = balances.entries.sortedWith(compareBy({ it.key != default }, { it.key.code })).map { it.value }
            DashboardSnapshot(
                today = today,
                horizon = horizon,
                horizonEnd = metrics.horizonEnd,
                balances = ordered,
                monthNet = monthNet.entries.sortedWith(compareBy({ it.key != default }, { it.key.code })).map { it.value },
                summaries = summaries,
                metrics = metrics,
                categories = db.categoryDao().all(),
                issues = schedule.issues,
                recent = movements.filter { !it.reversed }.take(RECENT_LIMIT),
                hasAnyData = movements.any { !it.reversed } || debts.isNotEmpty() || checks.isNotEmpty() ||
                    db.obligationDao().all().isNotEmpty() || balances.values.any { it.minor != 0L } ||
                    schedule.expected.any { it.kind == app.daftar.domain.metrics.ExpectedKind.INCOME },
                monthlyForecasts = monthlyForecasts,
            )
        }

    private suspend fun openDebts(): List<DebtReportItem> = db.debtDao().all()
        .filter { it.statusCached in OPEN_DEBT_STATES }
        .mapNotNull { debt ->
            val currency = Currency.fromCode(debt.currency) ?: return@mapNotNull null
            DebtReportItem(
                id = debt.id,
                person = debt.counterpartyName,
                direction = DebtDirection.valueOf(debt.direction),
                remaining = Money(debt.remainingCachedMinor, currency),
                originated = LocalDate.parse(debt.debtDate),
                due = debt.dueDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            )
        }

    /** Paid checks with a live settlement; [unappliedDebtIds] are linked debts not yet reduced (DR-37). */
    private fun reviewPayments(
        checks: List<CheckEntity>,
        settlements: Map<String, String>,
        movements: List<Movement>,
        links: List<DebtCheckLinkEntity>,
        debts: List<DebtReportItem>,
        debtSettlements: List<DebtSettlementEntity>,
    ): List<ReviewPaymentInput> = checks.filter { it.status == "PAID" }.mapNotNull { check ->
        val movementId = settlements[check.id] ?: return@mapNotNull null
        val movement = movements.find { it.id == movementId && !it.reversed } ?: return@mapNotNull null
        val unapplied = links.filter { it.checkId == check.id }.mapNotNull { link ->
            val debt = debts.find { it.id == link.debtId && it.remaining.minor > 0 } ?: return@mapNotNull null
            val applied = debtSettlements.any { it.debtId == debt.id && it.movementId == movementId }
            if (applied) null else debt.id
        }.distinct()
        ReviewPaymentInput(check.id, movement, unapplied)
    }

    private fun draftDate(check: CheckEntity): LocalDate =
        Instant.ofEpochMilli(check.createdAt).atZone(clock.zone()).toLocalDate()

    private companion object {
        const val RECENT_LIMIT = 5
        val OPEN_DEBT_STATES = setOf("ACTIVE", "PARTIALLY_PAID")
        val REPAIR_STATES = setOf("NEEDS_REPAIR", "NEEDS_CLASSIFICATION")
        val ACTIVE_CHECK_STATES = setOf("UPCOMING", "POSTPONED")
    }
}
