package app.daftar.feature.debts

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.db.AppDatabase
import app.daftar.data.ops.NewDebt
import app.daftar.data.ops.NewMovement
import app.daftar.data.ops.NewObligation
import app.daftar.domain.Outcome
import app.daftar.domain.debt.DebtDirection
import app.daftar.domain.debt.OriginationType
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
import app.daftar.work.ReminderSettings
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** M04-P02 ViewModels on a real (in-memory) ledger with the production triggers. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class DebtUiTest {

    @get:Rule val main = MainDispatcherRule(UnconfinedTestDispatcher())
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var graph: LedgerGraph
    private lateinit var db: AppDatabase
    private val clock = TestAppClock()
    private val today = clock.today
    private val food = "sys.expense.food"
    private val sales = "sys.income.sales"

    @Before
    fun setUp() = runBlocking {
        val (g, d) = inMemoryLedger(clock)
        graph = g; db = d
        graph.ops.enableCurrency(Currency.JOD, makeDefault = true)
        graph.ops.enableCurrency(Currency.USD, makeDefault = false)
    }

    @After fun tearDown() = db.close()

    private fun jod(minor: Long) = Money(minor, Currency.JOD)
    private val settings by lazy { ReminderSettings(PreferenceDataStoreFactory.create { File(tmp.root, "r.preferences_pb") }) }
    private fun formVm() = DebtFormViewModel(graph, SavedStateHandle(), settings).apply { start() }.also { vm -> eventually { vm.state.value.loaded } }

    private fun <T> Outcome<app.daftar.data.ops.OpResult<T>, app.daftar.data.ops.OpError>.v(): T = (this as Outcome.Ok).value.value

    // T01 acceptance: the impact text shown before saving matches the movement actually created.
    @Test
    fun impactMatchesTheCreatedMovement() {
        for (type in OriginationType.entries) for (pre in listOf(false, true)) {
            if (pre && !type.isCash) continue
            val vm = formVm()
            vm.setType(type); vm.setCounterparty("$type-$pre"); vm.setAmount("10"); vm.setPreExisting(pre)
            when (type) { OriginationType.CREDIT_SALE -> vm.setCategory(sales); OriginationType.CREDIT_PURCHASE -> vm.setCategory(food); else -> Unit }
            val impact = vm.state.value.impact!!
            vm.save()
            eventually { runBlocking { db.debtDao().all() }.any { it.counterpartyName == "$type-$pre" } }
            val movementId = runBlocking { db.debtDao().all() }.single { it.counterpartyName == "$type-$pre" }.originationMovementId
            val movement = movementId?.let { runBlocking { db.movementDao().find(it) } }
            when (impact) {
                DebtImpact.OUT_AS_PRINCIPAL -> assertEquals(Direction.OUT.name to Classification.PRINCIPAL_OUT.name, movement!!.direction to movement.classification)
                DebtImpact.IN_AS_PRINCIPAL -> assertEquals(Direction.IN.name to Classification.PRINCIPAL_IN.name, movement!!.direction to movement.classification)
                else -> assertNull("$type pre=$pre must create no movement", movement)
            }
            if (movement != null) assertEquals(10_000L, movement.amountMinor)
        }
        assertEquals(6, runBlocking { db.debtDao().all() }.size)
    }

    @Test
    fun formValidationAndSaveOnce() {
        val vm = formVm()
        vm.save()
        assertEquals(DebtFormError.TYPE_REQUIRED, vm.state.value.error)
        vm.setType(OriginationType.CASH_LENT); vm.setPreExisting(true)
        assertTrue(vm.state.value.preExisting)
        vm.setType(OriginationType.CREDIT_PURCHASE)
        assertFalse(vm.state.value.preExisting) // only cash loans can be pre-existing
        vm.save()
        assertEquals(DebtFormError.COUNTERPARTY, vm.state.value.error)
        vm.setCounterparty("Store"); vm.setAmount("25"); vm.save()
        assertEquals(DebtFormError.CATEGORY_REQUIRED, vm.state.value.error)
        assertTrue(vm.state.value.categories.all { it.kind == "EXPENSE" })
        vm.setCategory(food)
        vm.save(); vm.save()
        eventually { runBlocking { db.debtDao().all() }.size == 1 && !vm.state.value.saving }
        vm.save()
        Thread.sleep(200)
        assertEquals(1, runBlocking { db.debtDao().all() }.size)

        val cash = formVm()
        cash.setType(OriginationType.CASH_BORROWED); cash.setCounterparty("Bank"); cash.setAmount("5"); cash.setDate(today.plusDays(2)); cash.save()
        eventually { cash.state.value.error == DebtFormError.FUTURE_DATE }
    }

    // SCR-22: sides, status filters and open totals per currency.
    @Test
    fun listSidesFiltersAndTotals() {
        val vm = DebtsViewModel(graph)
        vm.state.launchIn(vm.viewModelScope)
        runBlocking {
            graph.ops.createDebt("UI:1", NewDebt(OriginationType.CASH_LENT, "A", jod(10_000), today))
            val b = graph.ops.createDebt("UI:2", NewDebt(OriginationType.CASH_LENT, "B", jod(5_000), today)).v()
            graph.ops.settleDebt("UI:3", b, 1, jod(5_000), today)
            graph.ops.createDebt("UI:4", NewDebt(OriginationType.CASH_LENT, "C", Money(700, Currency.USD), today))
            graph.ops.createDebt("UI:5", NewDebt(OriginationType.CASH_BORROWED, "D", jod(3_000), today))
        }
        eventually { vm.state.value.debts.size == 3 }
        assertEquals(setOf(jod(10_000), Money(700, Currency.USD)), vm.state.value.totals.toSet()) // the closed one is excluded
        vm.setFilter(DebtStatusFilter.CLOSED)
        eventually { vm.state.value.debts.map { it.counterpartyName } == listOf("B") }
        vm.setSide(DebtDirection.PAYABLE); vm.setFilter(DebtStatusFilter.ALL)
        eventually { vm.state.value.debts.map { it.counterpartyName } == listOf("D") }
        assertEquals(listOf(jod(3_000)), vm.state.value.totals)
    }

    private fun detail(id: String) = DebtDetailViewModel(graph).apply { load(id); state.launchIn(viewModelScope) }
        .also { vm -> eventually { vm.state.value.debt != null } }

    // TC-DEBT-07: pay part, then the rest; overpayment message; a double tap in one sheet pays once.
    @Test
    fun settleThroughTheSheet() {
        val id = runBlocking { graph.ops.createDebt("UI:d", NewDebt(OriginationType.CASH_BORROWED, "Bank", jod(100_000), today)).v() }
        val vm = detail(id)
        vm.openSettle()
        var done = 0
        vm.settle("30", today, null) { done++ }
        vm.settle("30", today, null) { done++ } // second tap ignored while busy / replayed by key
        eventually { vm.state.value.debt?.statusCached == "PARTIALLY_PAID" && !vm.state.value.busy }
        assertEquals(70_000L, vm.state.value.debt!!.remainingCachedMinor)
        assertEquals(2, runBlocking { db.movementDao().count() }) // origination + one payment
        vm.openSettle()
        vm.settle("70.001", today, null) {}
        eventually { vm.state.value.message == DebtMessage.OVERPAYMENT }
        vm.settle("70", today, null) {}
        eventually {
            val state = vm.state.value
            state.debt?.statusCached == "CLOSED" && state.payments.size == 2
        }
        assertEquals(2, vm.state.value.payments.size)
        assertEquals(Classification.PRINCIPAL_OUT.name, vm.state.value.payments.first().movement!!.classification)
    }

    // TC-DEBT-08: eligible payments, reclassification shown and required before anything changes.
    @Test
    fun applyExistingPaymentWithConfirmation() {
        val id = runBlocking { graph.ops.createDebt("UI:p", NewDebt(OriginationType.CREDIT_PURCHASE, "Store", jod(60_000), today, categoryId = food)).v() }
        val (other, usd, income, obligationPaid) = runBlocking {
            val other = graph.ops.recordMovement("UI:o", NewMovement(Direction.OUT, Classification.OTHER_OUTFLOW, null, jod(60_000), today)).v()
            val usd = graph.ops.recordMovement("UI:u", NewMovement(Direction.OUT, Classification.EXPENSE, food, Money(100, Currency.USD), today)).v()
            val income = graph.ops.recordMovement("UI:i", NewMovement(Direction.IN, Classification.INCOME, "sys.income.salary", jod(1_000), today)).v()
            val bill = graph.ops.createObligation("UI:b", NewObligation(ObligationType.BILL, "Bill", jod(2_000), "sys.expense.bills", today)).v()
            val paid = graph.ops.payObligation(bill, 0, 1, jod(2_000), today).v()
            listOf(other, usd, income, paid)
        }
        val vm = detail(id)
        vm.loadEligible()
        eventually { vm.state.value.eligible.isNotEmpty() }
        val ids = vm.state.value.eligible.map { it.movement.id }
        assertEquals(listOf(other), ids) // wrong currency, wrong direction and an obligation's payment are not offered
        assertFalse(usd in ids || income in ids || obligationPaid in ids)

        vm.apply(other, "60", confirmed = false) {}
        eventually { vm.state.value.reclassifyTo == Classification.EXPENSE }
        assertEquals(DebtMessage.RECLASSIFY_NEEDED, vm.state.value.message)
        assertEquals(60_000L, vm.state.value.debt!!.remainingCachedMinor) // nothing changed
        var applied = false
        vm.apply(other, "60", confirmed = true) { applied = true }
        eventually { applied && vm.state.value.debt?.statusCached == "CLOSED" }
        assertEquals(Classification.EXPENSE.name, runBlocking { db.movementDao().find(other)!!.classification })
        vm.loadEligible()
        eventually { vm.state.value.eligible.isEmpty() }
    }

    // TC-DEBT-09: manual close needs a reason, creates no movement.
    @Test
    fun manualCloseThroughTheDialog() {
        val id = runBlocking { graph.ops.createDebt("UI:m", NewDebt(OriginationType.CASH_LENT, "Friend", jod(20_000), today)).v() }
        val vm = detail(id)
        vm.closeManually(" ") {}
        eventually { vm.state.value.message == DebtMessage.REASON }
        var closed = false
        vm.closeManually("مسامحة") { closed = true }
        eventually { closed && vm.state.value.debt?.statusCached == "CLOSED_MANUALLY" }
        assertEquals(1, runBlocking { db.movementDao().count() }) // only the origination
        assertEquals(20_000L, vm.state.value.debt!!.remainingCachedMinor)
    }
}
