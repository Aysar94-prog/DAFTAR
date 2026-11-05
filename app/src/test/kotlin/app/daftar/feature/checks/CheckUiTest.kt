package app.daftar.feature.checks

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.db.AppDatabase
import app.daftar.data.ops.NewDebt
import app.daftar.data.ops.NewMovement
import app.daftar.data.ops.NewObligation
import app.daftar.domain.check.*
import app.daftar.data.ops.*
import app.daftar.feature.debts.DebtDetailViewModel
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
import java.util.UUID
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

/** M04-P04: manual review, process recreation, drafts, relationships and status changes. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class CheckUiTest {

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

    private val settings by lazy { ReminderSettings(PreferenceDataStoreFactory.create { File(tmp.root, "checks.preferences_pb") }) }
    private fun form(handle: SavedStateHandle = SavedStateHandle(), id: String? = null) = CheckFormViewModel(graph, handle, settings).apply { start(id) }
        .also { vm -> eventually { vm.state.value.loaded } }
    private fun complete(vm: CheckFormViewModel, number: String = "00012") {
        vm.setAmount("٦٠٫٠٠٠"); vm.setNumber(number); vm.setDue(today.plusDays(1)); vm.setBank("bank")
    }
    private fun rows() = runBlocking { db.checkDao().all() }
    private fun <T> Outcome<OpResult<T>, OpError>.value(): T = (this as Outcome.Ok).value.value
    private fun active(number: String = "00012"): String {
        val vm = form(); complete(vm, number); vm.confirm(); eventually { vm.state.value.finished }; return vm.state.value.checkId!!
    }

    @Test fun suggestionsRequireExplicitAcceptanceAndReviewedFieldsSurviveRecreation() = runBlocking {
        val id = graph.ops.createCheckDraft("ocr-review").value()
        val suggestion = app.daftar.data.db.CheckOcrSuggestionEntity("suggestion", id, "AMOUNT", "150.000", 0.85, "run", 1)
        db.checkDao().insertSuggestion(suggestion)
        val saved = SavedStateHandle(); val vm = form(saved, id)
        assertEquals("", vm.state.value.amount); assertFalse(vm.state.value.canActivate)
        assertNull(db.checkDao().find(id)!!.amountMinor)
        vm.useSuggestion(suggestion)
        assertEquals("150.000", vm.state.value.amount); assertTrue("AMOUNT" in vm.state.value.reviewedFields)
        assertNull(db.checkDao().find(id)!!.amountMinor)
        val recreated = form(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }), id)
        assertEquals("150.000", recreated.state.value.amount); assertTrue("AMOUNT" in recreated.state.value.reviewedFields)
        assertEquals("DRAFT", db.checkDao().find(id)!!.status); assertTrue(db.movementDao().all().isEmpty())
    }

    @Test fun checkNumberIsOptionalWhileFinancialFieldsAndCategoriesRemainValidated() {
        val vm = form()
        assertFalse(vm.state.value.canActivate); vm.confirm(); assertEquals(CheckMessage.AMOUNT, vm.state.value.message)
        vm.setAmount("60"); vm.confirm(); assertEquals(CheckMessage.DATE, vm.state.value.message)
        vm.setDue(today.plusDays(1)); assertTrue(vm.state.value.canActivate)
        vm.setPurpose(CheckPurpose.EXPENSE); vm.confirm(); assertEquals(CheckMessage.CATEGORY, vm.state.value.message)
        vm.setCategory(food); assertTrue(vm.state.value.canActivate)
        vm.setAmount("1.0001"); vm.confirm(); assertEquals(CheckMessage.AMOUNT, vm.state.value.message)
        assertTrue(rows().isEmpty()); assertTrue(vm.state.value.focusRequest > 0)
        vm.setAmount("60"); vm.confirm(); eventually { vm.state.value.finished }
        assertEquals(1, rows().size); assertNull(rows().single().checkNumber)
    }

    @Test fun activationIsSingleWithDoubleTapAndRecoveredAfterCommit() {
        val saved = SavedStateHandle(); val vm = form(saved)
        complete(vm); vm.confirm(); vm.confirm()
        eventually { vm.state.value.finished }
        assertEquals(1, rows().size); assertEquals("00012", rows().single().checkNumber); assertEquals("UPCOMING", rows().single().status)
        assertEquals(60000L, rows().single().amountMinor); assertEquals("OTHER_OUTFLOW", rows().single().classification)
        assertTrue(runBlocking { db.movementDao().all() }.isEmpty())
        val recreated = form(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))
        assertTrue(recreated.state.value.finished); recreated.confirm(); assertEquals(1, rows().size)
    }

    @Test fun fieldsSurviveRecreationAndIncompleteDraftKeepsChosenCurrency() {
        val saved = SavedStateHandle(); val vm = form(saved)
        vm.setNumber("001"); vm.setCurrency(Currency.USD); vm.setPayee("beneficiary"); vm.setNote("note")
        val recreated = form(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))
        assertEquals("001", recreated.state.value.number); assertEquals("note", recreated.state.value.note)
        recreated.saveDraft(); recreated.saveDraft(); eventually { recreated.state.value.finished }
        val row = rows().single(); assertEquals("DRAFT", row.status); assertNull(row.amountMinor); assertEquals("USD", row.currency)
        val reopened = form(id = row.id)
        assertEquals(Currency.USD, reopened.state.value.currency); assertEquals("beneficiary", reopened.state.value.payee)
        complete(reopened); reopened.confirm(); eventually { reopened.state.value.finished }
        assertEquals(1, rows().size); assertEquals("UPCOMING", rows().single().status)
    }

    @Test fun duplicateRequiresExplicitAcknowledgementWithoutCreatingMovement() {
        active(); val vm = form(); complete(vm); vm.confirm()
        eventually { vm.state.value.duplicates.isNotEmpty() && !vm.state.value.busy }
        assertEquals(1, rows().count { it.status == "UPCOMING" }); assertEquals(1, rows().count { it.status == "DRAFT" })
        vm.confirm(true); vm.confirm(true); eventually { vm.state.value.finished }
        assertEquals(2, rows().count { it.status == "UPCOMING" }); assertTrue(runBlocking { db.movementDao().all() }.isEmpty())
    }

    @Test fun todayPastAndMidnightPostImmediatelyAfterExplicitConfirmation() {
        assertTrue(CheckFeatures.immediatePayment)
        for (date in listOf(today, today.minusDays(1))) {
            val vm = form(); complete(vm); vm.setNumber(UUID.randomUUID().toString()); vm.setDue(date)
            assertTrue(vm.state.value.canActivate); vm.confirm(); eventually { vm.state.value.finished }
            assertEquals("PAID", rows().last().status)
        }
        val vm = form(); complete(vm); vm.setNumber(UUID.randomUUID().toString()); vm.setDue(today.plusDays(1))
        clock.millis += 86_400_000; vm.confirm(); eventually { vm.state.value.finished }
        assertEquals(3, runBlocking { db.movementDao().all() }.size)
        assertTrue(rows().all { it.status == "PAID" })
    }

    @Test fun staleDraftCannotActivateUsingOldVersion() {
        val id = runBlocking { graph.ops.createCheckDraft("initial").value() }
        val vm = form(id = id); complete(vm)
        runBlocking { graph.ops.saveCheckDraft("elsewhere", id, 1, CheckFields(number = "other"), 0).value() }
        vm.confirm(); eventually { vm.state.value.message == CheckMessage.STALE }
        assertEquals("DRAFT", rows().single().status); assertEquals("other", rows().single().checkNumber)
    }

    @Test fun linksUpdateBothDetailScreensAndStatusesNeverChangeDebt() = runBlocking {
        val d = graph.ops.createDebt("debt", NewDebt(OriginationType.CREDIT_PURCHASE, "person", Money(100000, Currency.JOD), today, categoryId = food)).value()
        val c = active()
        val checkVm = CheckDetailViewModel(graph, SavedStateHandle()).apply { load(c) }; val collector = checkVm.state.launchIn(checkVm.viewModelScope)
        val debtVm = DebtDetailViewModel(graph).apply { load(d) }; val debtCollector = debtVm.state.launchIn(debtVm.viewModelScope)
        eventually { checkVm.state.value.check != null && debtVm.state.value.debt != null }
        val linkVm = DebtCheckLinkViewModel(graph, SavedStateHandle()).apply { load(d, c) }
        eventually { linkVm.state.value.loaded }; linkVm.setCovers(true); linkVm.setAmount("60"); linkVm.link(); linkVm.link()
        eventually { checkVm.state.value.links.size == 1 && debtVm.state.value.linkedChecks.size == 1 }
        val link = db.checkDao().linksForDebt(d).single(); assertEquals(60000L, link.overlapAmountMinor)
        assertEquals(100000L, db.debtDao().find(d)!!.remainingCachedMinor)
        checkVm.openAction(); checkVm.change(CheckEvent.POSTPONE, today, {})
        eventually { checkVm.state.value.message == CheckMessage.FUTURE_ONLY }
        checkVm.openAction(); checkVm.change(CheckEvent.POSTPONE, today.plusDays(10), {})
        eventually { checkVm.state.value.check?.status == "POSTPONED" && !checkVm.state.value.busy }
        assertEquals(1, checkVm.state.value.check!!.dueRevision)
        checkVm.openAction(); checkVm.change(CheckEvent.CANCEL, null, {})
        eventually { checkVm.state.value.check?.status == "CANCELLED" && !checkVm.state.value.busy }
        assertEquals(100000L, db.debtDao().find(d)!!.remainingCachedMinor); assertTrue(db.movementDao().all().isEmpty())
        checkVm.unlink(link.id); eventually { checkVm.state.value.links.isEmpty() && debtVm.state.value.linkedChecks.isEmpty() }
        collector.cancel(); debtCollector.cancel()
    }

    @Test fun draftListDeletionAndCoverageRefusals() = runBlocking {
        val id = graph.ops.createCheckDraft("draft").value()
        val vm = ChecksViewModel(graph, SavedStateHandle()); val collector = vm.state.launchIn(vm.viewModelScope); vm.showDrafts(true)
        eventually { vm.state.value.checks.size == 1 }
        vm.delete(db.checkDao().find(id)!!); eventually { vm.state.value.checks.isEmpty() }
        val d = graph.ops.createDebt("debt", NewDebt(OriginationType.CREDIT_PURCHASE, "person", Money(100000, Currency.JOD), today, categoryId = food)).value()
        val c = active(); val linkVm = DebtCheckLinkViewModel(graph, SavedStateHandle()).apply { load(d, c) }
        eventually { linkVm.state.value.loaded }; linkVm.setCovers(true); linkVm.setAmount("60.001"); linkVm.link()
        eventually { linkVm.state.value.message == CheckMessage.OVERLAP && !linkVm.state.value.busy }
        assertTrue(db.checkDao().linksForDebt(d).isEmpty()); assertEquals(100000L, db.debtDao().find(d)!!.remainingCachedMinor)
        collector.cancel()
    }
    @Test fun deletingFromFormIsSingleAndRecoversNavigation() {
        val id = runBlocking { graph.ops.createCheckDraft("draft-form").value() }; val saved = SavedStateHandle()
        val vm = form(saved, id); vm.deleteDraft(); vm.deleteDraft(); eventually { vm.state.value.finished }
        assertNull(runBlocking { db.checkDao().find(id) })
        val recreated = form(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))
        assertTrue(recreated.state.value.finished); assertTrue(rows().isEmpty())
    }

    @Test fun applyingCheckPaymentHidesApplyActionOnBothScreens() = runBlocking {
        val d = graph.ops.createDebt("debt-paid", NewDebt(OriginationType.CREDIT_PURCHASE, "person", Money(100000, Currency.JOD), today, categoryId = food)).value()
        val c = active()
        graph.ops.linkDebtCheck("link-paid", d, c, CheckLinkType.CONTEXT).value()
        val m = graph.ops.payCheckManually("pay", c, 3, today).value()
        val vm = CheckDetailViewModel(graph, SavedStateHandle()).apply { load(c) }; val collector = vm.state.launchIn(vm.viewModelScope)
        eventually { vm.state.value.settlement != null && vm.state.value.links.size == 1 }
        assertFalse(vm.state.value.links.single().applied)
        graph.ops.applyMovementToDebt("apply", d, 1, m, Money(60000, Currency.JOD), confirmReclassification = true).value()
        eventually { vm.state.value.links.single().applied }
        assertEquals(40000L, db.debtDao().find(d)!!.remainingCachedMinor); assertEquals(1, db.movementDao().all().size)
        collector.cancel()
    }

    @Test fun reviewUsesMovementClassificationAndChangesOnlyTheExpenseColumn() = runBlocking {
        val vm = form(); complete(vm, "review"); vm.setDue(today); vm.confirm(); eventually { vm.state.value.finished }
        val review = CheckReviewViewModel(graph, SavedStateHandle()); val collector = review.state.launchIn(review.viewModelScope)
        eventually { review.state.value.types.size == 1 }
        assertEquals(60000L, review.state.value.amounts(review.state.value.types).single().minor)
        val period = app.daftar.domain.metrics.Period.month(java.time.YearMonth.from(today))
        val before = app.daftar.data.repository.LedgerRepository(db).totals(period)[Currency.JOD]!!
        val movementId = review.state.value.types.single().movement.id
        review.reclassify(review.state.value.types.single(), Classification.EXPENSE, food)
        eventually { review.state.value.changed && review.state.value.types.isEmpty() }
        val after = app.daftar.data.repository.LedgerRepository(db).totals(period)[Currency.JOD]!!
        assertEquals(before.totalOut, after.totalOut); assertEquals(before.income, after.income)
        assertEquals(before.principalOut, after.principalOut); assertEquals(60000L, after.expense.minor)
        assertEquals(0L, after.unclassifiedOut.minor)
        assertEquals(movementId, db.movementDao().all().single().id)
        assertEquals("OTHER_PAYMENT", db.checkDao().all().single().purpose)
        collector.cancel()
    }

    @Test fun repairDoesNotGuessCorruptAmountCurrencyOrPurpose(): Unit = runBlocking {
        val id = active("repair")
        val sql = db.openHelper.writableDatabase
        sql.execSQL("DROP TRIGGER check_fields_update")
        sql.execSQL("PRAGMA foreign_keys=OFF")
        sql.execSQL("UPDATE check_instrument SET amount_minor=60000.5, currency=NULL, purpose=NULL, classification=NULL, processing_state='NEEDS_REPAIR' WHERE id=?", arrayOf(id))
        sql.execSQL("PRAGMA foreign_keys=ON"); app.daftar.data.db.Triggers.apply(sql)
        val vm = form(id=id)
        assertTrue(vm.state.value.repair); assertEquals("", vm.state.value.amount); assertNull(vm.state.value.currency)
        assertFalse(vm.state.value.purposeReviewed); assertFalse(vm.state.value.canActivate)
        vm.setAmount("60.000"); vm.setCurrency(Currency.JOD); vm.setPurpose(CheckPurpose.OTHER_PAYMENT); vm.setDue(today)
        vm.confirm(); eventually { vm.state.value.finished }
        assertEquals("PAID", db.checkDao().find(id)!!.status)
        assertEquals(1, db.movementDao().all().size)
    }

}
