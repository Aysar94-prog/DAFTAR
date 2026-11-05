package app.daftar.feature.timeline

import androidx.lifecycle.viewModelScope
import androidx.lifecycle.ViewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.db.AppDatabase
import app.daftar.data.ops.NewMovement
import app.daftar.data.ops.NewObligation
import app.daftar.domain.Outcome
import app.daftar.domain.metrics.TimelineEvent
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.obligation.ObligationType
import app.daftar.feature.TestAppClock
import app.daftar.feature.eventually
import app.daftar.feature.inMemoryLedger
import app.daftar.feature.upcoming.UpcomingCalendarViewModel
import app.daftar.root.LedgerGraph
import app.daftar.testing.MainDispatcherRule
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** M03-P04 on a real (in-memory) ledger: the repository + ViewModels behind SCR-10 and SCR-12. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class TimelineUiTest {

    @get:Rule val main = MainDispatcherRule(UnconfinedTestDispatcher())

    private lateinit var graph: LedgerGraph
    private lateinit var db: AppDatabase
    private val clock = TestAppClock()
    private val today = clock.today
    private val bills = "sys.expense.bills"
    private val models = mutableListOf<ViewModel>()
    private fun <T : ViewModel> owned(model: T): T = model.also { models += it }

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

    private fun bill(title: String, due: LocalDate) = runBlocking {
        (graph.ops.createObligation("UI:$title", NewObligation(ObligationType.BILL, title, jod(10_000), bills, due)) as Outcome.Ok).value.value
    }

    // TC-TL-01 end to end: before payment one expected item; after payment exactly one actual event.
    @Test
    fun paidObligationBecomesOneActualEvent() {
        val vm = owned(TimelineViewModel(graph))
        vm.state.launchIn(vm.viewModelScope)
        runBlocking { graph.ops.recordMovement("UI:m", NewMovement(Direction.OUT, Classification.EXPENSE, "sys.expense.food", jod(2_000), today)) }
        val id = bill("Electricity", today.plusDays(3))
        eventually { vm.state.value.timeline.events.size == 2 }
        assertEquals(1, vm.state.value.timeline.todayIndex)

        runBlocking { graph.ops.payObligation(id, 0, 1, jod(10_000), today) }
        eventually {
            val events = vm.state.value.timeline.events
            events.size == 2 && events.all { it is TimelineEvent.Actual }
        }
        val payment = vm.state.value.timeline.events.filterIsInstance<TimelineEvent.Actual>()
            .single { it.movement.amount == jod(10_000) }
        assertEquals(setOf(app.daftar.domain.metrics.SourceBadge.OBLIGATION), payment.badges)
        assertEquals(0, vm.state.value.timeline.todayIndex)

        // Undo: the payment is reversed (gone) and the bill is expected again — still no duplicate.
        runBlocking { graph.ops.undoObligationPayment("UI:u", id, 2) }
        eventually { vm.state.value.timeline.events.count { it is TimelineEvent.Expected } == 1 }
        assertEquals(2, vm.state.value.timeline.events.size)

        vm.setFilter(TimelineFilter.ACTUAL)
        eventually { vm.state.value.timeline.events.all { it is TimelineEvent.Actual } }
        vm.setFilter(TimelineFilter.CHECKS)
        eventually { vm.state.value.filter == TimelineFilter.CHECKS }
        assertTrue(vm.state.value.timeline.events.isEmpty())
    }

    // SCR-12: Saturday-first month grid and day grouping from the same source.
    @Test
    fun calendarCellsAndDays() {
        val oct = UpcomingCalendarViewModel.monthCells(YearMonth.of(2026, 10)) // 1 Oct 2026 is a Thursday
        assertEquals(0, oct.size % 7)
        assertEquals(5, oct.indexOfFirst { it != null }) // Sat Sun Mon Tue Wed | Thu
        assertEquals(DayOfWeek.THURSDAY, oct[5]!!.dayOfWeek)
        assertEquals(31, oct.count { it != null })
        val feb = UpcomingCalendarViewModel.monthCells(YearMonth.of(2025, 2)) // 1 Feb 2025 is a Saturday
        assertEquals(LocalDate.of(2025, 2, 1), feb.first())
        assertEquals(28, feb.size)

        val vm = owned(UpcomingCalendarViewModel(graph))
        vm.state.launchIn(vm.viewModelScope)
        bill("A", today.plusDays(2)); bill("B", today.plusDays(2)); bill("C", today.plusDays(9))
        eventually { vm.state.value.byDay.size == 2 }
        assertEquals(listOf(jod(20_000)), UpcomingCalendarViewModel.totals(vm.state.value.byDay.getValue(today.plusDays(2))))
        assertNull(vm.state.value.byDay[today])
        assertTrue(vm.state.value.byDay.keys.toList() == listOf(today.plusDays(2), today.plusDays(9)))
    }
    @Test fun dateChangeRefreshesDerivedViewsWithoutFinancialWrites() {
        val id = bill("Tomorrow", today.plusDays(1))
        val upcoming = owned(app.daftar.feature.upcoming.UpcomingViewModel(graph))
        val calendar = owned(UpcomingCalendarViewModel(graph))
        val timeline = owned(TimelineViewModel(graph))
        val jobs = listOf(upcoming.state.launchIn(upcoming.viewModelScope), calendar.state.launchIn(calendar.viewModelScope), timeline.state.launchIn(timeline.viewModelScope))
        eventually { upcoming.state.value.groups.isNotEmpty() && calendar.state.value.byDay.isNotEmpty() && timeline.state.value.timeline.events.isNotEmpty() }
        clock.millis += 86400000
        app.daftar.data.repository.ScheduleRefresh.request()
        eventually { upcoming.state.value.today == today.plusDays(1) && calendar.state.value.today == today.plusDays(1) &&
            (timeline.state.value.timeline.events.single() as TimelineEvent.Expected).dueToday }
        assertEquals(app.daftar.feature.upcoming.UpcomingSection.DUE,upcoming.state.value.groups.single().section)
        assertEquals(1, runBlocking { db.obligationDao().find(id)!!.version })
        assertTrue(runBlocking { db.movementDao().all() }.isEmpty())
        jobs.forEach { it.cancel() }
    }

}
