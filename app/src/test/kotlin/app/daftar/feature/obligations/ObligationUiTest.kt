package app.daftar.feature.obligations

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.ViewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.ObligationEntity
import app.daftar.data.ops.NewObligation
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.obligation.ObligationType
import app.daftar.domain.obligation.SeriesFrequency
import app.daftar.feature.TestAppClock
import app.daftar.feature.eventually
import app.daftar.feature.inMemoryLedger
import app.daftar.feature.upcoming.ObligationArchiveViewModel
import app.daftar.feature.upcoming.UpcomingFilter
import app.daftar.feature.upcoming.UpcomingSection
import app.daftar.feature.upcoming.UpcomingViewModel
import app.daftar.root.LedgerGraph
import app.daftar.work.ReminderSettings
import app.daftar.testing.MainDispatcherRule
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** M03-P02 ViewModels on a real (in-memory) ledger with the production triggers. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class ObligationUiTest {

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

    @get:Rule val tmp = org.junit.rules.TemporaryFolder()

    private val reminderSettings by lazy {
        ReminderSettings(androidx.datastore.preferences.core.PreferenceDataStoreFactory.create { java.io.File(tmp.root, "r.preferences_pb") })
    }

    private fun formVm() = owned(ObligationFormViewModel(graph, SavedStateHandle(), reminderSettings))

    private fun jod(minor: Long) = Money(minor, Currency.JOD)

    private fun bill(title: String, due: LocalDate, amount: Long = 10_000, type: ObligationType = ObligationType.BILL) = runBlocking {
        (graph.ops.createObligation("UI:$title", NewObligation(type, title, jod(amount), bills, due)) as app.daftar.domain.Outcome.Ok).value.value
    }

    private fun row(id: String, due: String, amount: Long = 1, currency: String = "JOD", type: String = "BILL") = ObligationEntity(
        id, type, id, amount, currency, bills, due, due, 0, "PENDING", null, null, 0, null, 0, null, 1)

    // SCR-11 sections: overdue+today, next 7 days, rest of this month, later.
    @Test
    fun sectionsAndTotalsPerCurrency() {
        val t = LocalDate.of(2026, 10, 13)
        assertEquals(UpcomingSection.DUE, UpcomingViewModel.sectionOf(t.minusDays(3), t))
        assertEquals(UpcomingSection.DUE, UpcomingViewModel.sectionOf(t, t))
        assertEquals(UpcomingSection.THIS_WEEK, UpcomingViewModel.sectionOf(t.plusDays(7), t))
        assertEquals(UpcomingSection.THIS_MONTH, UpcomingViewModel.sectionOf(LocalDate.of(2026, 10, 31), t))
        assertEquals(UpcomingSection.LATER, UpcomingViewModel.sectionOf(LocalDate.of(2026, 11, 1), t))
        assertEquals(UpcomingSection.THIS_WEEK, UpcomingViewModel.sectionOf(LocalDate.of(2026, 10, 28), LocalDate.of(2026, 10, 25)))

        val groups = UpcomingViewModel.group(listOf(
            row("late", "2026-10-30", 5_000), row("a", "2026-10-10", 1_500), row("b", "2026-10-13", 2_500),
            row("usd", "2026-10-12", 700, currency = "USD"), row("w", "2026-10-15", 9_000),
        ), t)
        assertEquals(listOf(UpcomingSection.DUE, UpcomingSection.THIS_WEEK, UpcomingSection.THIS_MONTH), groups.map { it.section })
        assertEquals(listOf("a", "usd", "b"), groups[0].items.map { it.id }) // by due date
        assertEquals(setOf(jod(4_000), Money(700, Currency.USD)), groups[0].totals.toSet()) // never mixed
        assertTrue(UpcomingViewModel.matches(row("x", "2026-10-20", type = "INSTALLMENT"), UpcomingFilter.INSTALLMENT))
        assertFalse(UpcomingViewModel.matches(row("x", "2026-10-20"), UpcomingFilter.INSTALLMENT))
    }

    // T01 acceptance: a paid obligation leaves Upcoming and appears in the archive.
    @Test
    fun paidObligationMovesToArchive() {
        val upcoming = owned(UpcomingViewModel(graph))
        val archive = owned(ObligationArchiveViewModel(graph))
        upcoming.state.launchIn(upcoming.viewModelScopeForTest())
        archive.items.launchIn(archive.viewModelScopeForTest())
        val id = bill("Electricity", today.plusDays(2))
        bill("Water", today.plusDays(20))
        eventually { upcoming.state.value.groups.sumOf { it.items.size } == 2 }

        val detail = owned(ObligationDetailViewModel(graph)).apply { load(id) }
        detail.state.launchIn(detail.viewModelScopeForTest())
        eventually { detail.state.value.obligation != null }
        var paid = false
        detail.pay("10", today, null) { paid = true }
        eventually { paid }

        eventually { upcoming.state.value.groups.flatMap { it.items }.map { it.title } == listOf("Water") }
        eventually { archive.items.value.map { it.id } == listOf(id) }
        assertEquals(1, upcoming.state.value.archivedCount)
        upcoming.setFilter(UpcomingFilter.CHECK) // disabled until M04
        eventually { upcoming.state.value.filter == UpcomingFilter.CHECK }
        assertTrue(upcoming.state.value.groups.isEmpty())
        upcoming.setFilter(UpcomingFilter.INSTALLMENT)
        eventually { upcoming.state.value.groups.isEmpty() }
    }

    // SCR-13: a bill is saved once even when Save is tapped twice; reminders become a bitmask.
    @Test
    fun formSavesBillOnce() {
        val vm = formVm().apply { start() }
        eventually { vm.state.value.loaded }
        assertEquals(bills, vm.state.value.categoryId) // default category
        vm.save()
        assertEquals(ObligationFormError.TITLE_REQUIRED, vm.state.value.error)
        vm.setTitle("Internet"); vm.setAmount("25"); vm.setDueDate(today.plusDays(9)); vm.toggleReminder(7)
        vm.save(); vm.save()
        eventually { runBlocking { db.obligationDao().all().size } == 1 && !vm.state.value.saving }
        vm.save() // the same form key replays
        Thread.sleep(200)
        val saved = runBlocking { db.obligationDao().all() }.single()
        assertEquals(25_000L, saved.expectedAmountMinor)
        assertEquals(listOf(1, 3, 7), reminderDays(saved.reminderOffsets))
        assertEquals(today.plusDays(9).toString(), saved.dueDate)

        val far = formVm().apply { start() }
        eventually { far.state.value.loaded }
        far.setTitle("Far"); far.setAmount("1"); far.setDueDate(today.plusYears(11)); far.save()
        eventually { far.state.value.error == ObligationFormError.DATE_TOO_FAR }
    }

    // SCR-13 series: preview before saving (35 × 138.888 + 138.920) and the saved series matches it.
    @Test
    fun seriesPreviewMatchesSavedInstallments() {
        val vm = formVm().apply { start() }
        eventually { vm.state.value.loaded }
        vm.setType(ObligationType.INSTALLMENT)
        vm.setSeries(true); vm.setAmountIsTotal(true); vm.setAmount("5000"); vm.setCount("36")
        vm.setTitle("Car"); vm.setFrequency(SeriesFrequency.MONTHLY); vm.setDueDate(LocalDate.of(2026, 10, 31))
        assertEquals(SeriesPreview(36, jod(138_888), jod(138_920)), vm.state.value.preview)
        vm.setCount("121"); vm.save()
        assertEquals(ObligationFormError.COUNT, vm.state.value.error)
        vm.setCount("36"); vm.save()
        eventually { runBlocking { db.obligationDao().all().size } == 36 }
        val items = runBlocking { db.obligationDao().all() }.sortedBy { it.seriesIndex }
        assertEquals(138_920L, items.last().expectedAmountMinor)
        vm.setType(ObligationType.BILL)
        assertTrue(vm.state.value.isSeries) // a recurring bill keeps its selected schedule
        assertEquals(SeriesPreview(36, jod(5_000_000), jod(5_000_000)), vm.state.value.preview)
    }

    // SCR-14/15: postpone (TC-OBL-03), pay, "already paid" from another screen, undo (TC-OBL-05), cancel (TC-OBL-04).
    @Test
    fun detailActions() {
        val id = bill("Rent", today.plusDays(3), amount = 300_000)
        val a = owned(ObligationDetailViewModel(graph)).apply { load(id) }
        val b = owned(ObligationDetailViewModel(graph)).apply { load(id) } // a second screen
        a.state.launchIn(a.viewModelScopeForTest()); b.state.launchIn(b.viewModelScopeForTest())
        eventually { a.state.value.obligation != null && b.state.value.obligation != null }

        a.postpone(today.plusDays(10))
        eventually { a.state.value.obligation?.status == "POSTPONED" && a.state.value.dueChanges.size == 1 }
        assertEquals(1, a.state.value.obligation!!.dueRevision)

        a.pay("abc", today, null) {}
        eventually { a.state.value.message == DetailMessage.PAY_AMOUNT }
        a.pay("300", today.plusDays(1), null) {}
        eventually { a.state.value.message == DetailMessage.PAY_FUTURE }
        var paid = false
        a.pay("310", today, "ok") { paid = true }
        eventually { paid && a.state.value.paymentMovementId != null }
        eventually { b.state.value.obligation?.status == "PAID" }
        b.pay("310", today, null) {} // other screen: one movement only (TC-OBL-01)
        eventually { b.state.value.message == DetailMessage.ALREADY_PAID }
        assertEquals(1, runBlocking { db.movementDao().count() })
        assertEquals(310_000L, runBlocking { db.movementDao().all().single().amountMinor })

        a.undoPayment()
        eventually { a.state.value.obligation?.status == "PENDING" && a.state.value.paymentMovementId == null }
        assertTrue(runBlocking { db.movementDao().all().single().reversed })

        a.cancel()
        eventually { a.state.value.obligation?.status == "CANCELLED" }
        a.cancel()
        eventually { a.state.value.message == DetailMessage.INVALID }
        assertEquals(1, runBlocking { db.movementDao().count() }) // cancel never creates a movement
    }

    @Test
    fun reminderMaskRoundTrip() {
        assertEquals(0, reminderMask(emptySet()))
        assertEquals(0b1111, reminderMask(setOf(1, 3, 7, 14)))
        assertEquals(listOf(3, 14), reminderDays(reminderMask(setOf(3, 14))))
    }
}

/** The ViewModel's own scope, so `stateIn(WhileSubscribed)` flows run while a test collects them. */
private fun androidx.lifecycle.ViewModel.viewModelScopeForTest() = viewModelScope
