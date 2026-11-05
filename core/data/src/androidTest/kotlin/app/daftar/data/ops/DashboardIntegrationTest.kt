package app.daftar.data.ops

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.db.*
import app.daftar.data.repository.DashboardRepository
import app.daftar.data.repository.LedgerRepository
import app.daftar.data.repository.TimelineRepository
import app.daftar.data.security.KeystoreWrapper
import app.daftar.domain.Outcome
import app.daftar.domain.check.*
import app.daftar.domain.debt.OriginationType
import app.daftar.domain.metrics.DashboardHorizon
import app.daftar.domain.metrics.ExpectedTotals
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.obligation.ObligationType
import app.daftar.domain.time.AppClock
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** M05-P03-T01: the dashboard read model on the real encrypted database (TC-DASH-01..06, AE-05). */
@RunWith(AndroidJUnit4::class)
class DashboardIntegrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keystore = KeystoreWrapper()
    private val keyFile get() = File(context.noBackupFilesDir, "test-dashboard/db.wrapped")
    private lateinit var db: AppDatabase
    private lateinit var ops: FinancialOps
    private var instant = Instant.parse("2026-10-14T10:00:00Z")
    private var zone = ZoneId.of("UTC")
    private val clock = object : AppClock { override fun now() = instant; override fun zone() = zone }
    private val today get() = clock.today()
    private fun key() = "UI:${UUID.randomUUID()}"
    private fun money(n: Long = 60000) = Money(n, Currency.JOD)
    private val checks get() = db.checkDao()
    private fun <T> Outcome<OpResult<T>, OpError>.ok(): OpResult<T> {
        assertTrue("Expected Ok: $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }
    private fun reset() {
        context.deleteDatabase(AppDatabase.FILE_NAME)
        keyFile.parentFile?.deleteRecursively()
        keystore.deleteKey(KeystoreWrapper.ALIAS_DB_PASSPHRASE)
    }
    @Before fun setUp() = runBlocking {
        reset()
        db = (DatabaseOpener(context, DbKeyProvider(keystore, keyFile, context.getDatabasePath(AppDatabase.FILE_NAME))).open() as DatabaseState.Ready).database
        ops = FinancialOps(db, clock)
        ops.enableCurrency(Currency.JOD, true)
    }
    @After fun tearDown() { db.close(); reset() }
    private fun dashboard() = DashboardRepository(db, clock)
    private suspend fun movement(type: Classification, n: Long, currency: Currency = Currency.JOD, date: LocalDate = today): String =
        ops.recordMovement(key(), NewMovement(type.direction, type, when (type) {
            Classification.INCOME -> "sys.income.salary"; Classification.EXPENSE -> "sys.expense.food"; else -> null
        }, Money(n, currency), date)).ok().value

    @Test fun limitedReadKeepsOldReviewPaidChecksAndRecentAndMatchesFullHistory(): Unit = runBlocking {
        val current = instant
        instant = instant.minusSeconds(100L * 86_400)
        val oldCheck = ops.createCheckDraft(key()).ok().value
        ops.activateCheck(key(), oldCheck, 1, CheckFields("OLD", money(4000), today,
            CheckPurpose.EXPENSE, Classification.EXPENSE, "sys.expense.food")).ok()
        val paid = checks.liveSettlement(oldCheck)!!.movementId
        instant = current
        repeat(8) { movement(Classification.INCOME, 10_000L + it, date = today.minusMonths(2).minusDays(it.toLong())) }
        val review = movement(Classification.OTHER_OUTFLOW, 7000, date = today.minusYears(1))
        assertTrue(dashboard().snapshot(today).hasAnyData) // an old-only book is not empty
        val reversed = movement(Classification.EXPENSE, 900)
        ops.reverseMovement(key(), reversed, db.movementDao().find(reversed)!!.version).ok()
        instant = instant.plusMillis(1)
        movement(Classification.INCOME, 6000)
        ops.enableCurrency(Currency.USD, false)
        instant = instant.plusMillis(1)
        movement(Classification.INCOME, 1234, Currency.USD)
        val all = TimelineRepository(db).snapshot().movements
        val period = app.daftar.domain.metrics.Period.month(java.time.YearMonth.from(today))
        val snapshot = dashboard().snapshot(today)
        val totals = LedgerRepository(db).totals(period)
        for (currency in listOf(Currency.JOD, Currency.USD)) {
            assertEquals(app.daftar.domain.metrics.ComputePeriodSummary.fromTotals(totals.getValue(currency), all, period),
                snapshot.summary(currency))
        }
        assertEquals(all.filter { !it.reversed }.take(5).map { it.id }, snapshot.recent.map { it.id })
        assertFalse(snapshot.recent.any { it.id == review || it.id == paid })
        assertEquals(1, snapshot.metrics.review.reviewCount)
        assertEquals(listOf(7000L), snapshot.metrics.review.reviewAmounts.map { it.minor })
        assertEquals(1, snapshot.metrics.review.assumedCount) // classified paid check is outside month/recent
        assertTrue(db.movementDao().dashboardRows(period.start.toString(), period.endInclusive.toString()).size < all.size)
    }

    @Test fun invalidationRefreshesReversalsEnabledCurrencyAndOpeningBalance(): Unit = runBlocking {
        val movement = movement(Classification.INCOME, 1000)
        val snapshots = kotlinx.coroutines.channels.Channel<app.daftar.data.repository.DashboardSnapshot>(
            kotlinx.coroutines.channels.Channel.UNLIMITED)
        val job = launch(Dispatchers.Default) { dashboard().observe(DashboardHorizon.MONTH_END).collect { snapshots.send(it) } }
        suspend fun awaitMatching(predicate: (app.daftar.data.repository.DashboardSnapshot) -> Boolean) = withTimeout(10_000) {
            var value = snapshots.receive()
            while (!predicate(value)) value = snapshots.receive()
            value
        }
        try {
            awaitMatching { it.balance(Currency.JOD).minor == 1000L }
            ops.reverseMovement(key(), movement, db.movementDao().find(movement)!!.version).ok()
            awaitMatching { it.balance(Currency.JOD).minor == 0L && it.recent.none { row -> row.id == movement } }
            ops.enableCurrency(Currency.USD, false)
            awaitMatching { it.balances.any { money -> money.currency == Currency.USD } }
            ops.setOpeningBalance(key(), Money(777, Currency.USD), today).ok()
            awaitMatching { it.balance(Currency.USD).minor == 777L }
        } finally { job.cancelAndJoin(); snapshots.close() }
    }

    /** AE-05 and TC-DASH-01: the dashboard agrees with the domain queries and counts the covered debt once. */
    @Test fun dashboardMatchesDomainQueriesAndAggregatesCoveredDebtOnce(): Unit = runBlocking {
        val debt = ops.createDebt(key(), NewDebt(OriginationType.CREDIT_PURCHASE, "person", money(100_000), today,
            dueDate = today.plusDays(5), categoryId = "sys.expense.food")).ok().value
        val check = ops.createCheckDraft(key()).ok().value
        val purpose = CheckPurpose.OTHER_PAYMENT
        ops.activateCheck(key(), check, 1, CheckFields("D01", money(60_000), today.plusDays(4), purpose, purpose.classification)).ok()
        ops.linkDebtCheck(key(), debt, check, CheckLinkType.COVERS, money(60_000)).ok()

        val snapshot = dashboard().snapshot(today, DashboardHorizon.MONTH_END)
        // TC-DASH-01: every number comes from the same domain queries.
        val schedule = TimelineRepository(db).snapshot()
        assertEquals(LedgerRepository(db).recordedBalances(today), snapshot.balances.associate { it.currency to it })
        val expected = ExpectedTotals.sum(schedule.expected.filter { !it.dueDate.isAfter(snapshot.horizonEnd) }, schedule.coverage).single()
        assertEquals(expected.minor, snapshot.balance(Currency.JOD).minor - snapshot.metrics.projection(Currency.JOD)!!.projected.minor)
        // DR-36 / INV-20: the aggregate is 100 while the debt and the check keep their own amounts.
        assertEquals(60_000L, snapshot.metrics.upcomingFor(Currency.JOD)!!.total.minor)
        assertEquals(100_000L, snapshot.metrics.debtsFor(Currency.JOD)!!.payable.minor)
        assertEquals(0L, snapshot.metrics.debtsFor(Currency.JOD)!!.receivable.minor)
        assertEquals(-100_000L, snapshot.metrics.projection(Currency.JOD)!!.projected.minor)
        assertEquals(0L, snapshot.metrics.projection(Currency.JOD)!!.expectedReceivable.minor)
        assertFalse(snapshot.metrics.possibleOverlap)
        assertTrue(snapshot.metrics.review.isEmpty)
        // The order of the nearest dues follows the effective dates.
        assertEquals(listOf(check, debt), snapshot.metrics.nearest.map { it.id })
    }

    /**
     * TC-DASH-03/04: a covered debt is deducted exactly once (INV-20; the display-time clip itself is
     * covered by `DashboardTest.coverageIsClippedToTheSmallerSideAndNeverOverDeducts`) and the overlap
     * tag appears for an unlinked pair.
     */
    @Test fun coverageIsDeductedOnceAndOverlapIsTaggedWhileUnlinked(): Unit = runBlocking {
        val first = ops.createDebt(key(), NewDebt(OriginationType.CREDIT_PURCHASE, "a", money(30_000), today,
            dueDate = today.plusDays(3), categoryId = "sys.expense.food")).ok().value
        ops.createDebt(key(), NewDebt(OriginationType.CREDIT_PURCHASE, "b", money(50_000), today,
            dueDate = today.plusDays(6), categoryId = "sys.expense.food")).ok()
        val check = ops.createCheckDraft(key()).ok().value
        val purpose = CheckPurpose.OTHER_PAYMENT
        ops.activateCheck(key(), check, 1, CheckFields("D02", money(60_000), today.plusDays(4), purpose, purpose.classification)).ok()
        // Linked to the 30 debt for its full remaining: the deduction never exceeds the debt (INV-20).
        ops.linkDebtCheck(key(), first, check, CheckLinkType.COVERS, money(30_000)).ok()

        val snapshot = dashboard().snapshot(today, DashboardHorizon.MONTH_END)
        val schedule = TimelineRepository(db).snapshot()
        // 60 check + (30 debt - 30 clipped) + 50 debt = 110 while both debts keep their own amounts.
        assertEquals(110_000L, ExpectedTotals.sum(schedule.expected, schedule.coverage).single().minor)
        assertEquals(110_000L, snapshot.balance(Currency.JOD).minor - snapshot.metrics.projection(Currency.JOD)!!.projected.minor)
        assertEquals(60_000L, snapshot.metrics.upcomingFor(Currency.JOD)!!.total.minor)
        assertEquals(80_000L, snapshot.metrics.debtsFor(Currency.JOD)!!.payable.minor)
        // The second payable debt shares the horizon with that check without a link, so DR-23 warns.
        assertTrue(snapshot.metrics.possibleOverlap)
    }

    /** TC-DASH-05/06: the review card counts unclassified outflows and currencies are never combined. */
    @Test fun reviewCardAndCurrencySeparationFollowTheLedger(): Unit = runBlocking {
        ops.enableCurrency(Currency.USD, false)
        ops.setOpeningBalance(key(), money(500_000), today).ok()
        movement(Classification.OTHER_OUTFLOW, 40_000)
        movement(Classification.INCOME, 9_000, Currency.USD)

        val snapshot = dashboard().snapshot(today, DashboardHorizon.MONTH_END)
        assertEquals(1, snapshot.metrics.review.reviewCount)
        assertEquals(listOf(40_000L), snapshot.metrics.review.reviewAmounts.map { it.minor })
        assertEquals(0, snapshot.metrics.review.assumedCount)
        assertEquals(460_000L, snapshot.balance(Currency.JOD).minor)
        assertEquals(9_000L, snapshot.balance(Currency.USD).minor)
        assertEquals(460_000L, snapshot.metrics.projection(Currency.JOD)!!.projected.minor)
        assertEquals(9_000L, snapshot.metrics.projection(Currency.USD)!!.projected.minor)
        assertEquals(setOf(Currency.JOD, Currency.USD), snapshot.metrics.projections.map { it.currency }.toSet())
        assertTrue(snapshot.metrics.upcoming.isEmpty())
        assertEquals(2, snapshot.balances.size)
        assertEquals(2, snapshot.recent.size)
        assertTrue(snapshot.hasAnyData)
        // TC-DASH-01 again: the month summary of each currency equals the ledger totals of that currency only.
        val ledger = LedgerRepository(db)
        val period = app.daftar.domain.metrics.Period.month(java.time.YearMonth.from(today))
        assertEquals(ledger.totals(period).getValue(Currency.JOD), snapshot.summary(Currency.JOD).totals)
        assertEquals(ledger.totals(period).getValue(Currency.USD), snapshot.summary(Currency.USD).totals)
    }

    /** TC-DASH-02: the horizon decides which obligations and checks enter the numbers, and observe() agrees. */
    @Test fun horizonLimitsWhichObligationsEnterTheProjection(): Unit = runBlocking {
        val salaryJson = """{"amount_minor":300000,"currency":"JOD","frequency":"MONTHLY","anchor_date":"${today.plusDays(32)}","next_index":0,"active":true}"""
        db.auditEventDao().insert(AuditEventEntity(UUID.randomUUID().toString(), "scheduled_income", "salary", "CONFIGURED", null, salaryJson, clock.now().toEpochMilli()))
        val salaryOnly = dashboard().snapshot(today)
        assertTrue(salaryOnly.hasAnyData) // next-month income must not leave the dashboard in its empty state
        assertEquals(0L, salaryOnly.monthlyForecast(Currency.JOD).income.minor)
        assertEquals(0L, salaryOnly.summary(Currency.JOD).totals.totalIn.minor)
        val incomeDates = TimelineRepository(db, clock).snapshot().expected.filter { it.kind == app.daftar.domain.metrics.ExpectedKind.INCOME }
        assertTrue(app.daftar.domain.metrics.TimelineBuilder.byDay(incomeDates).containsKey(today.plusDays(32)))
        ops.createObligation(key(), NewObligation(ObligationType.BILL, "this month", money(10_000), "sys.expense.bills", today.plusDays(2))).ok()
        ops.createObligation(key(), NewObligation(ObligationType.BILL, "far", money(20_000), "sys.expense.bills", today.plusDays(80))).ok()
        val repo = dashboard()
        val month = repo.snapshot(today, DashboardHorizon.MONTH_END)
        assertEquals(10_000L, month.metrics.upcomingFor(Currency.JOD)!!.total.minor)
        assertEquals(1, month.metrics.nearest.size)
        val ninety = repo.snapshot(today, DashboardHorizon.DAYS_90)
        assertEquals(600_000L, ninety.metrics.projection(Currency.JOD)!!.scheduledIncome.minor)
        assertEquals(570_000L, ninety.metrics.projection(Currency.JOD)!!.projected.minor)
        assertEquals(30_000L, ninety.metrics.upcomingFor(Currency.JOD)!!.total.minor)
        assertEquals(today.plusDays(80), ninety.metrics.nearest.last().dueDate)
        assertEquals(today.plusDays(90), ninety.horizonEnd)
        val observed = repo.observe(DashboardHorizon.MONTH_END).first()
        assertEquals(month.metrics.upcomingFor(Currency.JOD)!!.total.minor, observed.metrics.upcomingFor(Currency.JOD)!!.total.minor)
        assertEquals(month.balances, observed.balances)
    }

    /** FR-DASH-07/09: paying a check moves it from "upcoming" to the review list and the recent movements. */
    @Test fun paidCheckLeavesUpcomingAndEntersReviewAndRecent(): Unit = runBlocking {
        val check = ops.createCheckDraft(key()).ok().value
        val purpose = CheckPurpose.OTHER_PAYMENT
        // Due tomorrow: activating a check that is already due pays it inside the same operation (02 §8.4).
        ops.activateCheck(key(), check, 1, CheckFields("D03", money(60_000), today.plusDays(1), purpose, purpose.classification)).ok()
        val before = dashboard().snapshot(today, DashboardHorizon.MONTH_END)
        assertEquals(60_000L, before.metrics.upcomingFor(Currency.JOD)!!.total.minor)
        assertEquals(-60_000L, before.metrics.projection(Currency.JOD)!!.projected.minor)
        assertEquals(0, before.summary(Currency.JOD).reviewCount)
        // The next day the scheduler pays the due check (assumed OTHER_PAYMENT, TC-DASH-05).
        instant = instant.plusSeconds(86_400)
        assertEquals(1, ops.reconcileDueChecks().paidCheckIds.size)
        val after = dashboard().snapshot(today, DashboardHorizon.MONTH_END)
        assertTrue(after.metrics.upcoming.isEmpty())
        assertEquals(1, after.metrics.review.reviewCount)
        assertEquals(listOf(60_000L), after.metrics.review.reviewAmounts.map { it.minor })
        assertEquals(1, after.metrics.review.assumedCount)
        assertEquals(1, after.recent.size)
        assertEquals(-60_000L, after.balance(Currency.JOD).minor)
        assertEquals(-60_000L, after.metrics.projection(Currency.JOD)!!.projected.minor)
        assertEquals(1, after.summary(Currency.JOD).reviewCount)
    }
}
