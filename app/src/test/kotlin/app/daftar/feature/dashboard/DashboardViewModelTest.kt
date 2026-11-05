package app.daftar.feature.dashboard

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.db.AppDatabase
import app.daftar.data.ops.NewMovement
import app.daftar.data.ops.NewObligation
import app.daftar.domain.Outcome
import app.daftar.domain.metrics.DashboardHorizon
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.obligation.ObligationType
import app.daftar.feature.TestAppClock
import app.daftar.feature.eventually
import app.daftar.feature.inMemoryLedger
import app.daftar.root.LedgerGraph
import app.daftar.testing.MainDispatcherRule
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** M05-P03-T01 on a real (in-memory) ledger: the repository + ViewModel behind SCR-05. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class DashboardViewModelTest {

    @get:Rule val main = MainDispatcherRule(UnconfinedTestDispatcher())

    private lateinit var graph: LedgerGraph
    private lateinit var db: AppDatabase
    private val clock = TestAppClock()
    private val today = clock.today
    private val food = "sys.expense.food"
    private val models = mutableListOf<DashboardViewModel>()

    @Before
    fun setUp() = runBlocking {
        val (g, d) = inMemoryLedger(clock)
        graph = g; db = d
        graph.ops.enableCurrency(Currency.JOD, makeDefault = true)
    }

    @After fun tearDown() = runBlocking {
        models.forEach { it.viewModelScope.coroutineContext[Job]?.cancelAndJoin() }
        db.close()
    }

    private fun jod(minor: Long) = Money(minor, Currency.JOD)

    private fun started(): DashboardViewModel = DashboardViewModel(graph, SavedStateHandle()).also {
        models += it
        it.state.launchIn(it.viewModelScope)
    }

    private suspend fun movement(type: Classification, minor: Long, currency: Currency = Currency.JOD, date: LocalDate = today) {
        val category = when (type) {
            Classification.INCOME -> "sys.income.salary"
            Classification.EXPENSE -> food
            else -> null
        }
        graph.ops.recordMovement("UI:${UUID.randomUUID()}", NewMovement(type.direction, type, category, Money(minor, currency), date))
    }

    // SCR-05: a fresh ledger shows the empty state without inventing numbers.
    @Test
    fun freshLedgerShowsTheEmptyStateWithTheDefaultCurrency() {
        val vm = started()
        eventually { vm.state.value.snapshot?.hasAnyData == false }
        val snapshot = vm.state.value.snapshot!!
        assertEquals(Currency.JOD, vm.state.value.currency)
        assertEquals(Currency.JOD, snapshot.defaultCurrency)
        assertEquals(0L, snapshot.balance(Currency.JOD).minor)
        assertTrue(snapshot.recent.isEmpty())
        assertEquals(0, snapshot.metrics.review.reviewCount)
        assertEquals(DashboardHorizon.MONTH_END, snapshot.horizon)
    }

    // FR-DASH-01/02/03 + TC-DASH-01: the month figures and the balance come from one read, per currency.
    @Test
    fun monthFiguresAndBalanceComeFromTheSameLedgerRead() {
        runBlocking { movement(Classification.INCOME, 100_000); movement(Classification.EXPENSE, 25_000) }
        val vm = started()
        eventually { vm.state.value.snapshot?.balance(Currency.JOD)?.minor == 75_000L }
        val snapshot = vm.state.value.snapshot!!
        val summary = snapshot.summary(Currency.JOD)
        assertEquals(100_000L, summary.totals.totalIn.minor)
        assertEquals(100_000L, summary.totals.income.minor)
        assertEquals(25_000L, summary.totals.totalOut.minor)
        assertEquals(25_000L, summary.totals.expense.minor)
        assertEquals(0L, summary.totals.principalOut.minor)
        assertEquals(0, summary.reviewCount)
        assertEquals(75_000L, snapshot.metrics.projection(Currency.JOD)!!.projected.minor)
        assertEquals(today, snapshot.today)
        assertEquals(LocalDate.of(2026, 10, 31), snapshot.horizonEnd)
        assertEquals(2, snapshot.recent.size)
        assertEquals(listOf(Currency.JOD), snapshot.balances.map { it.currency })
        assertEquals(Money.zero(Currency.USD), snapshot.balance(Currency.USD))
        assertEquals(jod(75_000), snapshot.monthNet(Currency.JOD))
    }

    @Test
    fun dashboardBalancesUseOnlyCurrentMonthAndShowOpeningSeparately() = runBlocking {
        graph.ops.setOpeningBalance("UI:opening", jod(50_000), today.minusMonths(2).withDayOfMonth(1))
        movement(Classification.INCOME, 10_000, date = today)
        movement(Classification.EXPENSE, 3_000, date = today)
        movement(Classification.EXPENSE, 9_000, date = today.withDayOfMonth(1).minusDays(1))

        val snapshot = graph.dashboard.snapshot(today)

        assertEquals(jod(57_000), snapshot.balance(Currency.JOD))
        assertEquals(jod(7_000), snapshot.monthNet(Currency.JOD))
        assertEquals(3_000L, snapshot.summary(Currency.JOD).totals.totalOut.minor)
    }

    // FR-DASH-04 / TC-DASH-02: the horizon chip decides which obligations count.
    @Test
    fun horizonChipChangesWhichObligationsAreInside() {
        runBlocking {
            (graph.ops.createObligation(
                "UI:november", NewObligation(ObligationType.BILL, "November", jod(10_000), food, today.plusDays(20)),
            ) as Outcome.Ok).value.value
        }
        val vm = started()
        eventually { vm.state.value.snapshot != null }
        assertEquals(DashboardHorizon.MONTH_END, vm.state.value.snapshot!!.horizon)
        assertEquals(null, vm.state.value.snapshot!!.metrics.upcomingFor(Currency.JOD))
        assertTrue(vm.state.value.snapshot!!.metrics.nearest.isEmpty())

        vm.setHorizon(DashboardHorizon.DAYS_30)
        eventually { vm.state.value.snapshot?.horizon == DashboardHorizon.DAYS_30 }
        eventually { vm.state.value.snapshot!!.metrics.upcomingFor(Currency.JOD)?.total?.minor == 10_000L }
        assertEquals(today.plusDays(20), vm.state.value.snapshot!!.metrics.nearest.single().dueDate)
    }

    // TC-DASH-06: choosing a currency switches the whole card set and never mixes currencies.
    @Test
    fun choosingACurrencyKeepsEachCurrencySeparate() {
        runBlocking {
            graph.ops.enableCurrency(Currency.USD, makeDefault = false)
            movement(Classification.INCOME, 100_000)
            movement(Classification.INCOME, 9_000, Currency.USD)
        }
        val vm = started()
        eventually { vm.state.value.snapshot?.balance(Currency.USD)?.minor == 9_000L }
        assertEquals(Currency.JOD, vm.state.value.currency)
        assertEquals(100_000L, vm.state.value.snapshot!!.balance(Currency.JOD).minor)

        vm.chooseCurrency(Currency.USD.code)
        eventually { vm.state.value.currency == Currency.USD }
        val snapshot = vm.state.value.snapshot!!
        assertEquals(9_000L, snapshot.balance(Currency.USD).minor)
        assertEquals(9_000L, snapshot.summary(Currency.USD).totals.totalIn.minor)
        assertEquals(0L, snapshot.summary(Currency.USD).totals.expense.minor)
        assertEquals(100_000L, snapshot.balance(Currency.JOD).minor)
        assertEquals(listOf(Currency.JOD), snapshot.otherCurrencies(Currency.USD).map { it.currency })
    }

    // FR-DASH-07/09 + TC-DASH-05: the review card and the newest-five list follow the ledger.
    @Test
    fun reviewCardAndRecentListFollowTheLedger() {
        runBlocking {
            (1..6).forEach { movement(Classification.EXPENSE, it * 1_000L, date = today.minusDays(it.toLong())) }
            movement(Classification.OTHER_OUTFLOW, 60_000)
        }
        val vm = started()
        eventually { vm.state.value.snapshot?.metrics?.review?.reviewCount == 1 }
        val snapshot = vm.state.value.snapshot!!
        assertEquals(listOf(60_000L), snapshot.metrics.review.reviewAmounts.map { it.minor })
        assertEquals(1, snapshot.summary(Currency.JOD).reviewCount)
        assertEquals(5, snapshot.recent.size)
        assertEquals(60_000L, snapshot.recent.first().amount.minor)
        assertTrue(snapshot.recent.none { it.reversed })
    }

    // The repository surfaces a failure instead of crashing the screen, and retry re-subscribes.
    @Test
    fun retryRebuildsTheSnapshotAndKeepsTheChoices() {
        val vm = started()
        eventually { vm.state.value.snapshot != null }
        vm.setHorizon(DashboardHorizon.DAYS_90)
        vm.chooseCurrency(Currency.JOD.code)
        vm.retry()
        eventually { vm.state.value.snapshot?.horizon == DashboardHorizon.DAYS_90 }
        assertEquals(Currency.JOD, vm.state.value.currency)
        assertEquals(1, vm.state.value.attempt)
    }
}
