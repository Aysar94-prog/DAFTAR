package app.daftar.feature.transactions

import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.db.AppDatabase
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Direction
import app.daftar.feature.TestAppClock
import app.daftar.feature.eventually
import app.daftar.feature.inMemoryLedger
import app.daftar.lock.AppLockController
import app.daftar.lock.TestLockClock
import app.daftar.lock.testVerifier
import app.daftar.root.LedgerGraph
import app.daftar.testing.MainDispatcherRule
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

/** M02-P03-T02 ViewModel behaviour on a real (in-memory) ledger with the production triggers. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class MovementFormViewModelTest {

    @get:Rule val main = MainDispatcherRule(UnconfinedTestDispatcher())
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var graph: LedgerGraph
    private lateinit var db: AppDatabase
    private val clock = TestAppClock()
    private val food = "sys.expense.food"

    @Before
    fun setUp() = runBlocking {
        val (g, d) = inMemoryLedger(clock)
        graph = g; db = d
        graph.ops.enableCurrency(Currency.JOD, makeDefault = true)
    }

    @After fun tearDown() = db.close()

    private fun vm(handle: SavedStateHandle = SavedStateHandle()) =
        MovementFormViewModel(graph, AppLockController(testVerifier(File(tmp.root, "pin")), TestLockClock()), handle, null)

    private fun started(direction: Direction = Direction.OUT, editingId: String? = null, handle: SavedStateHandle = SavedStateHandle()) =
        vm(handle).apply {
            start(direction, editingId)
            eventually { state.value.loaded }
        }

    private fun count() = runBlocking { db.movementDao().count() }

    @Test
    fun loadsDefaultCurrencyAndExpenseCategories() {
        val vm = started()
        assertEquals(Currency.JOD, vm.state.value.currency)
        assertEquals(11, vm.state.value.categories.size)
        assertEquals(clock.today, vm.state.value.date)
    }

    // TC-TXN-01 + TC-TXN-02: rapid double save -> exactly one movement.
    @Test
    fun doubleSaveRecordsOnce() {
        val vm = started()
        vm.setAmount("12.5"); vm.setCategory(food)
        vm.save(); vm.save()
        eventually { count() == 1 && !vm.state.value.saving }
        vm.save() // a third tap after completion replays the same operation key
        Thread.sleep(300)
        assertEquals(1, count())
        val m = runBlocking { db.movementDao().all().single() }
        assertEquals(12_500L, m.amountMinor)
        assertEquals("EXPENSE", m.classification)
    }

    // TC-TXN-02 after process death: the same form key survives in SavedStateHandle.
    @Test
    fun recreatedFormReusesOperationKey() {
        val handle = SavedStateHandle()
        started(handle = handle).apply { setAmount("3"); setCategory(food); save() }
        eventually { count() == 1 }
        started(handle = handle).apply { setAmount("3"); setCategory(food); save() }
        Thread.sleep(300)
        assertEquals(1, count())
    }

    // TC-TXN-04/06 and DR-40.
    @Test
    fun validationErrors() {
        val vm = started()
        vm.save()
        assertEquals(AmountParser.Reason.EMPTY, vm.state.value.amountError)
        vm.setAmount("1.2345")
        vm.save()
        assertEquals(AmountParser.Reason.TOO_MANY_DECIMALS, vm.state.value.amountError)
        vm.setAmount("5")
        vm.save()
        assertEquals(FormError.CATEGORY_REQUIRED, vm.state.value.error)
        vm.setCategory(food)
        vm.setDate(clock.today.plusDays(1))
        assertEquals(FormError.FUTURE_DATE, vm.state.value.error)
        vm.save()
        Thread.sleep(200)
        assertEquals(0, count())
        vm.setDate(clock.today.minusDays(1))
        vm.save()
        eventually { count() == 1 }
    }

    @Test
    fun arabicDigitsAreAccepted() {
        val vm = started()
        vm.setAmount("١٢٫٥"); vm.setCategory(food); vm.save()
        eventually { count() == 1 }
        assertEquals(12_500L, runBlocking { db.movementDao().all().single().amountMinor })
    }

    // TC-TXN-03: possible duplicate is only a hint.
    @Test
    fun duplicateHintIsNonBlocking() {
        started().apply { setAmount("7"); setCategory(food); save() }
        eventually { count() == 1 }
        val second = started()
        second.setAmount("7"); second.setCategory(food)
        eventually { second.state.value.possibleDuplicate }
        second.save()
        eventually { count() == 2 }
    }

    @Test
    fun incomeUsesIncomeCategories() {
        val vm = started(Direction.IN)
        assertTrue(vm.state.value.categories.all { it.kind == "INCOME" })
        vm.setAmount("1000"); vm.setCategory("sys.income.salary"); vm.save()
        eventually { count() == 1 }
        assertEquals("INCOME", runBlocking { db.movementDao().all().single().classification })
    }

    // DR-41: a note-only edit changes in place; an amount change is a correction (reversal + new).
    @Test
    fun editNoteInPlaceButCorrectAmount() {
        started().apply { setAmount("10"); setCategory(food); save() }
        eventually { count() == 1 }
        val id = runBlocking { db.movementDao().all().single().id }

        started(editingId = id).apply { setNote("lunch"); save() }
        eventually { runBlocking { db.movementDao().find(id)?.note } == "lunch" }
        assertEquals(1, count())

        val edit = started(editingId = id)
        edit.setAmount("11"); edit.save()
        eventually { count() == 2 }
        val all = runBlocking { db.movementDao().all() }
        assertTrue(all.single { it.id == id }.reversed)
        val corrected = all.single { it.id != id }
        assertEquals(id, corrected.supersedesId)
        assertEquals(11_000L, corrected.amountMinor)
        assertEquals("lunch", corrected.note)
        assertEquals(Money(-11_000, Currency.JOD), runBlocking { graph.ledger.recordedBalances(clock.today).getValue(Currency.JOD) })
    }

    @Test
    fun noAttachmentServiceMeansAttachmentErrorNotCrash() {
        val vm = started()
        var cleaned = false
        vm.importAttachment({ null }, null, null, app.daftar.data.attachment.ImportSource.PHOTO_PICKER, "RECEIPT") { cleaned = true }
        assertEquals(FormError.ATTACHMENT_FAILED, vm.state.value.error)
        assertTrue(cleaned)
        assertFalse(vm.state.value.importing)
        assertNull(vm.state.value.amountError)
    }

}
