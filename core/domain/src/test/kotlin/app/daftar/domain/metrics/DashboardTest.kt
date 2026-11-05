package app.daftar.domain.metrics

import app.daftar.domain.movement
import app.daftar.domain.debt.DebtDirection
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Provenance
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

/** TC-DASH-02..06 and AE-05 (09 §2) for the pure dashboard metrics (02 §6.1, DR-23, DR-35/36). */
class DashboardTest {
    @Test fun scheduledIncomeRaisesProjectionForEachHorizonWithoutRaisingObligations() {
        val income = listOf(
            item(ExpectedKind.INCOME, "oct", 300_000, LocalDate.of(2026, 10, 25)),
            item(ExpectedKind.INCOME, "nov", 300_000, LocalDate.of(2026, 11, 10)),
            item(ExpectedKind.INCOME, "dec", 300_000, LocalDate.of(2026, 12, 10)),
            item(ExpectedKind.INCOME, "usd", 90_000, LocalDate.of(2026, 10, 25), Currency.USD),
            item(ExpectedKind.INCOME, "posted", 800_000, LocalDate.of(2026, 10, 25), settled = true),
        )
        val rows = income + item(ExpectedKind.BILL, "bill", 350_000, LocalDate.of(2026, 10, 20))
        val monthly = build(expected = rows)
        assertEquals(-50_000L, monthly.projection(jod)!!.projected.minor)
        assertEquals(300_000L, monthly.projection(jod)!!.scheduledIncome.minor)
        assertEquals(350_000L, monthly.upcomingFor(jod)!!.total.minor)
        assertEquals(90_000L, monthly.projection(Currency.USD)!!.projected.minor)
        assertEquals(250_000L, build(expected = rows, horizon = DashboardHorizon.DAYS_30).projection(jod)!!.projected.minor)
        assertEquals(550_000L, build(expected = rows, horizon = DashboardHorizon.DAYS_90).projection(jod)!!.projected.minor)
        val timeline = TimelineBuilder.build(emptyList(), emptyMap(), rows, today)
        assertTrue(timeline.events.filterIsInstance<TimelineEvent.Expected>().any { it.item.kind == ExpectedKind.INCOME })
        assertEquals(2, TimelineBuilder.byDay(rows)[LocalDate.of(2026, 10, 25)]!!.size)
        val groups = ReportGrouping.upcoming(rows, emptyList(), jod, Period.month(java.time.YearMonth.from(today)), ReportBucket.MONTH)
        assertEquals(350_000L, groups.single().forecast.minor)
        assertEquals(300_000L, groups.single().originalByKind[ExpectedKind.INCOME]!!.minor)
    }
    private val today = LocalDate.of(2026, 10, 14)
    private val jod = Currency.JOD

    private fun item(kind: ExpectedKind, id: String, minor: Long, due: LocalDate, currency: Currency = jod,
        settled: Boolean = false) =
        ExpectedItem(kind, id, id, Money(minor, currency), due, settled = settled)

    private fun debt(id: String, direction: DebtDirection, minor: Long, due: LocalDate? = null,
        currency: Currency = jod) =
        DebtReportItem(id, id, direction, Money(minor, currency), today, due)

    private fun build(
        balances: Map<Currency, Money> = mapOf(jod to Money.zero(jod)),
        expected: List<ExpectedItem> = emptyList(),
        coverage: List<ExpectedCoverage> = emptyList(),
        debts: List<DebtReportItem> = emptyList(),
        horizon: DashboardHorizon = DashboardHorizon.MONTH_END,
        review: ReviewCard = DashboardBuilder.reviewCard(emptyList(), emptyList(), 0, emptyList(), today),
    ) = DashboardBuilder.build(today, horizon, balances, expected, coverage, debts, review)

    @Test fun monthEndHorizonNeverEndsBeforeTodayAndSupportsThirtyAndNinetyDays() {
        assertEquals(LocalDate.of(2026, 10, 31), DashboardHorizon.MONTH_END.end(today))
        assertEquals(LocalDate.of(2026, 11, 30), DashboardHorizon.MONTH_END.end(LocalDate.of(2026, 11, 30)))
        assertEquals(today.plusDays(30), DashboardHorizon.DAYS_30.end(today))
        assertEquals(today.plusDays(90), DashboardHorizon.DAYS_90.end(today))
    }

    /** AE-05 / TC-AE-05: credit purchase 100 with a 60 check covering 60 -> aggregate 100, not 160. */
    @Test fun explicitCoverageKeepsBothRecordsSeparateAndAggregatesOnce() {
        val check = item(ExpectedKind.CHECK, "c", 60_000, LocalDate.of(2026, 10, 20))
        val payable = item(ExpectedKind.DEBT, "d", 100_000, LocalDate.of(2026, 10, 25))
        val coverage = listOf(ExpectedCoverage("c", "d", Money(60_000, jod)))
        val metrics = build(expected = listOf(check, payable), coverage = coverage,
            debts = listOf(debt("d", DebtDirection.PAYABLE, 100_000, due = LocalDate.of(2026, 10, 25))))
        // DR-36: the aggregate is 100, and both original amounts stay visible.
        assertEquals(100_000L, ExpectedTotals.sum(listOf(check, payable), coverage).single().minor)
        assertEquals(60_000L, metrics.upcoming.single().total.minor)
        val debts = metrics.debtsFor(jod)!!
        assertEquals(100_000L, debts.payable.minor)
        assertEquals(0L, debts.receivable.minor)
        // 02 §6.1: recorded balance − upcoming obligations/checks − payable debts due + unpaid overlap.
        assertEquals(-100_000L, metrics.projection(jod)!!.projected.minor)
        assertFalse(metrics.possibleOverlap)
    }

    /** TC-DASH-03: the deduction is clipped to the current remaining amount (INV-20). */
    @Test fun coverageIsClippedToTheSmallerSideAndNeverOverDeducts() {
        val smallDebt = item(ExpectedKind.DEBT, "d", 30_000, LocalDate.of(2026, 10, 20))
        val bigCheck = item(ExpectedKind.CHECK, "c", 60_000, LocalDate.of(2026, 10, 21))
        val clipped = build(balances = mapOf(jod to Money(50_000, jod)),
            expected = listOf(smallDebt, bigCheck),
            coverage = listOf(ExpectedCoverage("c", "d", Money(60_000, jod))))
        assertEquals(60_000L, ExpectedTotals.sum(listOf(smallDebt, bigCheck),
            listOf(ExpectedCoverage("c", "d", Money(60_000, jod)))).single().minor)
        assertEquals(-10_000L, clipped.projection(jod)!!.projected.minor)

        val smallCheck = item(ExpectedKind.CHECK, "c2", 20_000, LocalDate.of(2026, 10, 21))
        val bigDebt = item(ExpectedKind.DEBT, "d2", 100_000, LocalDate.of(2026, 10, 22))
        val other = build(expected = listOf(smallCheck, bigDebt),
            coverage = listOf(ExpectedCoverage("c2", "d2", Money(60_000, jod))))
        assertEquals(-100_000L, other.projection(jod)!!.projected.minor)
    }

    /** TC-DASH-02: obligations and checks in the horizon, sorted, never mixing currencies. */
    @Test fun upcomingIncludesOverdueAndBoundaryItemsAndExcludesBeyondTheHorizon() {
        val overdue = item(ExpectedKind.BILL, "b1", 10_000, LocalDate.of(2026, 10, 1))
        val inside = item(ExpectedKind.INSTALLMENT, "i1", 15_000, LocalDate.of(2026, 10, 20))
        val boundary = item(ExpectedKind.CHECK, "c1", 25_000, LocalDate.of(2026, 10, 31))
        val beyond = item(ExpectedKind.BILL, "b2", 100_000, LocalDate.of(2026, 11, 1))
        val settled = item(ExpectedKind.BILL, "b3", 50_000, LocalDate.of(2026, 10, 15), settled = true)
        val usd = item(ExpectedKind.CHECK, "c2", 40, LocalDate.of(2026, 10, 18), currency = Currency.USD)
        val metrics = build(expected = listOf(overdue, inside, boundary, beyond, settled, usd))
        val jodRow = metrics.upcomingFor(jod)!!
        assertEquals(50_000L, jodRow.total.minor)
        assertEquals(listOf("b1", "i1", "c1"), jodRow.items.map { it.id })
        assertEquals(40L, metrics.upcomingFor(Currency.USD)!!.total.minor)
        assertEquals(2, metrics.upcoming.size)
        // FR-DASH-08: nearest 5, still ordered by due date and deduplicated by kind + id.
        assertEquals(listOf("b1", "c2", "i1", "c1"), metrics.nearest.map { it.id })
        assertEquals(4, metrics.nearest.size)
    }

    @Test fun nearestIsCappedAtFiveItems() {
        val items = (1..7).map { item(ExpectedKind.BILL, "b$it", 1_000, today.plusDays(it.toLong())) }
        assertEquals(5, build(expected = items).nearest.size)
        assertEquals(listOf("b1", "b2", "b3", "b4", "b5"), build(expected = items).nearest.map { it.id })
    }

    /** TC-DASH-04: an open payable debt and an active check with no confirmed link may double count. */
    @Test fun possibleOverlapWarnsOnlyWhenAnUnlinkedPayableAndCheckShareTheHorizon() {
        val check = item(ExpectedKind.CHECK, "c", 60_000, LocalDate.of(2026, 10, 20))
        val payable = item(ExpectedKind.DEBT, "d", 100_000, LocalDate.of(2026, 10, 25))
        assertTrue(build(expected = listOf(check, payable)).possibleOverlap)
        assertFalse(build(expected = listOf(check, payable), coverage = listOf(ExpectedCoverage("c", "d", Money(60_000, jod)))).possibleOverlap)
        assertFalse(build(expected = listOf(payable)).possibleOverlap)
        assertFalse(build(expected = listOf(check)).possibleOverlap)
        // A second, unlinked payable while the first is covered still warns (the check might be for it).
        assertTrue(build(expected = listOf(check, payable, item(ExpectedKind.DEBT, "d2", 5_000, LocalDate.of(2026, 10, 28)))).possibleOverlap)
    }

    /** TC-DASH-06: every number is per currency; nothing is summed across currencies (DR-11/DR-22). */
    @Test fun currenciesAreNeverCombined() {
        val balances = mapOf(jod to Money(1_000_000, jod), Currency.USD to Money(500_000, Currency.USD))
        val metrics = build(balances = balances,
            expected = listOf(item(ExpectedKind.BILL, "b", 100_000, LocalDate.of(2026, 10, 20)),
                item(ExpectedKind.BILL, "u", 50_000, LocalDate.of(2026, 10, 21), currency = Currency.USD)),
            debts = listOf(debt("d", DebtDirection.PAYABLE, 200_000), debt("du", DebtDirection.PAYABLE, 100_000, currency = Currency.USD)))
        assertEquals(2, metrics.projections.size)
        assertEquals(900_000L, metrics.projection(jod)!!.projected.minor)
        assertEquals(450_000L, metrics.projection(Currency.USD)!!.projected.minor)
        assertEquals(200_000L, metrics.debtsFor(jod)!!.payable.minor)
        assertEquals(100_000L, metrics.debtsFor(Currency.USD)!!.payable.minor)
        assertEquals(100_000L, metrics.upcomingFor(jod)!!.total.minor)
        assertEquals(50_000L, metrics.upcomingFor(Currency.USD)!!.total.minor)
    }

    /** FR-DASH-05: open receivables/payables per currency, remaining only, no historical claim (DR-35). */
    @Test fun debtSummaryUsesRemainingPerDirectionAndCurrency() {
        val metrics = build(debts = listOf(
            debt("r1", DebtDirection.RECEIVABLE, 40_000, due = LocalDate.of(2026, 10, 20)),
            debt("r2", DebtDirection.RECEIVABLE, 60_000),
            debt("p1", DebtDirection.PAYABLE, 30_000, due = LocalDate.of(2026, 10, 25)),
            debt("p2", DebtDirection.PAYABLE, 70_000, currency = Currency.USD)))
        val rows = metrics.debtsFor(jod)!!
        assertEquals(100_000L, rows.receivable.minor)
        assertEquals(30_000L, rows.payable.minor)
        assertEquals(70_000L, metrics.debtsFor(Currency.USD)!!.payable.minor)
        // "متوقع تحصيله" is only the receivable with a due date inside the horizon (02 §6.1).
        assertEquals(40_000L, metrics.projection(jod)!!.expectedReceivable.minor)
        assertEquals(0L, metrics.projection(jod)!!.projected.minor)
    }

    @Test fun settledExpectedItemsAndFutureReceivablesStayOutOfTheProjection() {
        val futureDebt = debt("r", DebtDirection.RECEIVABLE, 90_000, due = LocalDate.of(2026, 12, 1))
        val settledBill = item(ExpectedKind.BILL, "b", 10_000, LocalDate.of(2026, 10, 15), settled = true)
        val metrics = build(balances = mapOf(jod to Money(10_000, jod)), expected = listOf(settledBill), debts = listOf(futureDebt))
        assertEquals(10_000L, metrics.projection(jod)!!.projected.minor)
        assertEquals(0L, metrics.projection(jod)!!.expectedReceivable.minor)
        assertTrue(metrics.nearest.isEmpty())
        assertTrue(metrics.upcoming.isEmpty())
        // But the future receivable is still part of the debt summary (remaining, not a period total).
        assertEquals(90_000L, metrics.debtsFor(jod)!!.receivable.minor)
    }

    /** TC-DASH-05: the card counts match the review list (OTHER_OUTFLOW, assumed, repairs, unapplied, drafts). */
    @Test fun reviewCardCountsUnclassifiedAssumedUnappliedRepairsAndDrafts() {
        val unclassified = movement(Classification.OTHER_OUTFLOW, 60_000, provenance = Provenance.AUTO_ASSUMED)
        val manualExtra = movement(Classification.OTHER_OUTFLOW, 5_000)
        val card = DashboardBuilder.reviewCard(
            payments = listOf(
                ReviewPaymentInput("c1", unclassified, listOf("d1", "d1")),
                ReviewPaymentInput("c2", movement(Classification.EXPENSE, 25_000), emptyList()),
            ),
            otherUnclassified = listOf(manualExtra, manualExtra),
            repairs = 2,
            draftDates = listOf(today.minusDays(7), today.minusDays(1)),
            today = today,
        )
        assertEquals(2, card.reviewCount) // one OTHER_OUTFLOW payment + one manual movement, deduplicated
        assertEquals(listOf(65_000L), card.reviewAmounts.map { it.minor })
        assertEquals(1, card.assumedCount)
        assertEquals(listOf(60_000L), card.assumedAmounts.map { it.minor })
        assertEquals(2, card.repairs)
        assertEquals(1, card.unapplied)
        assertEquals(2, card.drafts)
        assertEquals(7, card.oldestDraftDays)
        assertFalse(card.isEmpty)
        assertTrue(DashboardBuilder.reviewCard(emptyList(), emptyList(), 0, emptyList(), today).isEmpty)
    }

    @Test fun reviewCardIgnoresReversedPaymentsAndHandlesCurrencies() {
        val usd = movement(Classification.OTHER_OUTFLOW, 100, currency = Currency.USD)
        val card = DashboardBuilder.reviewCard(
            payments = listOf(ReviewPaymentInput("c1", usd, emptyList()), ReviewPaymentInput("c2", movement(Classification.OTHER_OUTFLOW, 9_000, reversed = true), emptyList())),
            otherUnclassified = emptyList(), repairs = 0, draftDates = listOf(today.plusDays(2)), today = today)
        assertEquals(1, card.reviewCount)
        assertEquals(listOf(Money(100, Currency.USD)), card.reviewAmounts)
        assertEquals(0, card.oldestDraftDays)
    }

    @Test fun projectionAlwaysEqualsTheCanonicalAggregateOfTheHorizon() {
        val expected = listOf(
            item(ExpectedKind.CHECK, "c", 60_000, LocalDate.of(2026, 10, 20)),
            item(ExpectedKind.DEBT, "d", 100_000, LocalDate.of(2026, 10, 25)),
            item(ExpectedKind.BILL, "b", 7_500, LocalDate.of(2026, 10, 30)),
            item(ExpectedKind.DEBT, "out", 999_000, LocalDate.of(2026, 12, 1)),
            item(ExpectedKind.CHECK, "usd", 200, LocalDate.of(2026, 10, 22), currency = Currency.USD),
        )
        val coverage = listOf(ExpectedCoverage("c", "d", Money(60_000, jod)))
        val balances = mapOf(jod to Money(500_000, jod), Currency.USD to Money(1_000, Currency.USD))
        val metrics = build(balances = balances, expected = expected, coverage = coverage)
        val inHorizon = expected.filter { !it.dueDate.isAfter(metrics.horizonEnd) }
        val canonical = ExpectedTotals.sum(inHorizon, coverage).associate { it.currency to it.minor }
        assertEquals(canonical, metrics.projections.associate { it.currency to (balances.getValue(it.currency).minor - it.projected.minor) })
        assertEquals(67_500L, metrics.upcomingFor(jod)!!.total.minor)
        assertEquals(200L, metrics.upcomingFor(Currency.USD)!!.total.minor)
    }
}
