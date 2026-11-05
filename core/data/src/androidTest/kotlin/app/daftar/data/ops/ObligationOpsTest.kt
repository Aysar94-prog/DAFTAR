package app.daftar.data.ops

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.db.AppDatabase
import app.daftar.data.db.DatabaseOpener
import app.daftar.data.db.DatabaseState
import app.daftar.data.db.DbKeyProvider
import app.daftar.data.repository.LedgerRepository
import app.daftar.data.security.KeystoreWrapper
import app.daftar.domain.DomainError
import app.daftar.domain.Outcome
import app.daftar.domain.metrics.Period
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.obligation.ObligationEvent
import app.daftar.domain.obligation.ObligationStatus
import app.daftar.domain.obligation.ObligationType
import app.daftar.domain.obligation.SeriesFrequency
import app.daftar.domain.time.AppClock
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** M03-P01 on the real encrypted database: obligation operations, cascades and triggers. */
@RunWith(AndroidJUnit4::class)
class ObligationOpsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keystore = KeystoreWrapper()
    private val keyFile get() = File(context.noBackupFilesDir, "test-ledger/db.wrapped")
    private lateinit var db: AppDatabase
    private lateinit var ops: FinancialOps
    private lateinit var repo: LedgerRepository
    private var faultAt: String? = null

    private val clock = object : AppClock {
        override fun now(): Instant = LocalDate.of(2026, 10, 13).atTime(10, 0).atZone(zone()).toInstant()
        override fun zone(): ZoneId = ZoneId.of("Asia/Amman")
    }
    private val today = LocalDate.of(2026, 10, 13)
    private val october = Period.month(YearMonth.of(2026, 10))
    private val bills = "sys.expense.bills"

    private class InjectedCrash(point: String) : RuntimeException(point)

    private fun reset() {
        context.deleteDatabase(AppDatabase.FILE_NAME)
        keyFile.parentFile?.deleteRecursively()
        keystore.deleteKey(KeystoreWrapper.ALIAS_DB_PASSPHRASE)
    }

    @Before
    fun setUp() = runBlocking {
        reset()
        val dbFile = context.getDatabasePath(AppDatabase.FILE_NAME)
        db = (DatabaseOpener(context, DbKeyProvider(keystore, keyFile, dbFile)).open() as DatabaseState.Ready).database
        ops = FinancialOps(db, clock) { point -> if (point == faultAt) throw InjectedCrash(point) }
        repo = LedgerRepository(db)
        ops.enableCurrency(Currency.JOD, makeDefault = true)
        assertTrue("seeded bills category", db.categoryDao().find(bills) != null)
    }

    @After
    fun tearDown() {
        db.close()
        reset()
    }

    private fun key() = "UI:${UUID.randomUUID()}"
    private fun jod(minor: Long) = Money(minor, Currency.JOD)
    private val dao get() = db.obligationDao()

    private fun <T> Outcome<OpResult<T>, OpError>.ok(): OpResult<T> {
        if (this is Outcome.Err) fail("expected Ok but was $error")
        return (this as Outcome.Ok).value
    }

    private suspend fun newBill(amount: Long = 45_000, due: LocalDate = today.plusDays(5)) =
        ops.createObligation(key(), NewObligation(ObligationType.BILL, "Electricity", jod(amount), bills, due)).ok().value

    private suspend fun pay(id: String, amount: Long? = null): Outcome<OpResult<String>, OpError> {
        val o = dao.find(id)!!
        return ops.payObligation(id, o.dueRevision, o.version, jod(amount ?: o.expectedAmountMinor), today)
    }

    private suspend fun expenses() = repo.totals(october)[Currency.JOD]?.expense ?: jod(0)

    private fun count(table: String) =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { it.moveToFirst(); it.getInt(0) }

    /** INV-22: a PAID obligation has exactly one live (non-reversed) payment movement; others have none. */
    private suspend fun assertInv22() {
        for (o in dao.all()) {
            val live = dao.settlements(o.id).count { s -> s.reversedAt == null && !db.movementDao().find(s.movementId)!!.reversed }
            assertEquals("INV-22 for ${o.id} (${o.status})", if (o.status == ObligationStatus.PAID.name) 1 else 0, live)
            assertEquals(live, dao.settlements(o.id).count { it.reversedAt == null })
        }
    }

    private suspend fun snapshot(): List<Any?> = listOf(
        dao.all(), count("obligation_settlement"), count("obligation_series"), count("due_date_change"),
        db.movementDao().count(), count("movement_reversal"), count("operation_log"), expenses(),
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM obligation_settlement WHERE reversed_at IS NULL").use { it.moveToFirst(); it.getInt(0) },
    )

    // TC-OBL-01: paying twice (double tap, a second screen, a retry) records one movement.
    @Test
    fun payingTwiceRecordsOneMovement() = runBlocking {
        val id = newBill()
        val before = dao.find(id)!!
        val first = pay(id).ok()
        val doubleTap = ops.payObligation(id, before.dueRevision, before.version, jod(45_000), today).ok() // same screen state
        assertFalse(first.replayed)
        assertTrue(doubleTap.replayed)
        assertEquals(first.value, doubleTap.value)
        // A second screen opened after the payment derives the same OBLIGATION_PAY key and replays it.
        val secondScreen = pay(id).ok()
        assertTrue(secondScreen.replayed)
        assertEquals(first.value, secondScreen.value)
        assertEquals(1, db.movementDao().count())
        assertEquals(jod(45_000), expenses())
        val m = db.movementDao().find(first.value)!!
        assertEquals("OBLIGATION_PAYMENT", m.sourceType)
        assertEquals(Classification.EXPENSE.name, m.classification)
        assertEquals(bills, m.categoryId)
        assertTrue(db.operationLogDao().find("OBLIGATION_PAY:$id:0") != null)
        assertEquals(ObligationStatus.PAID.name, dao.find(id)!!.status)
        assertInv22()
    }

    // 02 §9.3: the paid amount may differ from the expected amount; the movement carries what was paid.
    @Test
    fun paidAmountMayDifferFromExpected() = runBlocking {
        val id = newBill(45_000)
        val movementId = pay(id, amount = 47_250).ok().value
        assertEquals(47_250L, db.movementDao().find(movementId)!!.amountMinor)
        assertEquals(45_000L, dao.find(id)!!.expectedAmountMinor)
        assertEquals(jod(47_250), expenses())
    }

    // TC-OBL-02 / TC-FIN-CRASH-01: a crash after any write of any obligation operation leaves no
    // partial state, and a retry with the same key then succeeds exactly once.
    @Test
    fun crashAfterAnyWriteLeavesNoTraceAndRetrySucceeds() = runBlocking {
        /** Crash at [point], check nothing changed, then the same call succeeds once and replays after. */
        suspend fun crashThenRetry(point: String, run: suspend () -> Outcome<OpResult<String>, OpError>) {
            val before = snapshot()
            faultAt = point
            try {
                run()
                fail("expected injected crash at $point")
            } catch (expected: InjectedCrash) {
            } finally {
                faultAt = null
            }
            assertEquals("partial state after crash at $point", before, snapshot())
            assertFalse("first success after crash at $point", run().ok().replayed)
            assertTrue("replay after crash at $point", run().ok().replayed)
            assertInv22()
        }

        // Creation and postponement.
        val series = NewInstallmentSeries("Car", jod(360_000), amountIsTotal = true, count = 12,
            frequency = SeriesFrequency.MONTHLY, firstDueDate = today.plusDays(10), categoryId = bills)
        key().let { k -> crashThenRetry("obligation") { ops.createObligation(k, NewObligation(ObligationType.BILL, "Water", jod(9_000), bills, today)) } }
        key().let { k -> crashThenRetry("series") { ops.createInstallmentSeries(k, series) } }
        key().let { k -> crashThenRetry("installments") { ops.createInstallmentSeries(k, series) } }
        val postponed = newBill()
        key().let { k -> crashThenRetry("postpone") { ops.postponeObligation(k, postponed, 1, today.plusDays(30)) } }

        // Payment: every write point, each on a fresh bill; the key is derived from the obligation.
        for (point in listOf("movement", "settlement", "obligation-status", "operation-log")) {
            val id = newBill()
            crashThenRetry(point) { ops.payObligation(id, 0, 1, jod(45_000), today) }
            assertEquals(ObligationStatus.PAID.name, dao.find(id)!!.status)
        }

        // Undo: every write point, each on a freshly paid bill.
        for (point in listOf("undo-reversal", "settlement-reversed", "obligation-reopened")) {
            val id = newBill()
            pay(id).ok()
            val k = key()
            crashThenRetry(point) { ops.undoObligationPayment(k, id, 2) }
            assertEquals(ObligationStatus.PENDING.name, dao.find(id)!!.status)
        }
        assertEquals(jod(4 * 45_000L), expenses())
    }

    // TC-OBL-03: postponing keeps the original date, increments the revision, and logs the change.
    @Test
    fun postponeKeepsHistory() = runBlocking {
        val id = newBill(due = LocalDate.of(2026, 10, 18))
        ops.postponeObligation(key(), id, 1, LocalDate.of(2026, 10, 25), "salary late").ok()
        ops.postponeObligation(key(), id, 2, LocalDate.of(2026, 11, 2)).ok()
        val o = dao.find(id)!!
        assertEquals(ObligationStatus.POSTPONED.name, o.status)
        assertEquals("2026-11-02", o.dueDate)
        assertEquals("2026-10-18", o.originalDueDate)
        assertEquals(2, o.dueRevision)
        val history = dao.dueDateChanges(id)
        assertEquals(listOf("2026-10-18" to "2026-10-25", "2026-10-25" to "2026-11-02"), history.map { it.oldDate to it.newDate })
        assertEquals(listOf(1, 2), history.map { it.newRevision })
        assertEquals(Outcome.Err(OpError.Rule(DomainError.SameDueDate)), ops.postponeObligation(key(), id, 3, LocalDate.of(2026, 11, 2)))
        assertEquals(Outcome.Err(OpError.StaleVersion), ops.postponeObligation(key(), id, 1, LocalDate.of(2026, 12, 1)))
        // The pay key follows the revision.
        pay(id).ok()
        assertTrue(db.operationLogDao().find("OBLIGATION_PAY:$id:2") != null)
        assertEquals(1, db.movementDao().count())
    }

    // TC-OBL-04: cancelling creates no movement and closes the obligation.
    @Test
    fun cancelCreatesNoMovement() = runBlocking {
        val id = newBill()
        ops.cancelObligation(key(), id, 1).ok()
        val o = dao.find(id)!!
        assertEquals(ObligationStatus.CANCELLED.name, o.status)
        assertTrue(o.cancelledAt != null)
        assertEquals(0, db.movementDao().count())
        assertEquals(Outcome.Err(OpError.Rule(DomainError.InvalidTransition(ObligationStatus.CANCELLED, ObligationEvent.PAY))), pay(id))
        assertEquals(Outcome.Err(OpError.Rule(DomainError.InvalidTransition(ObligationStatus.CANCELLED, ObligationEvent.CANCEL))),
            ops.cancelObligation(key(), id, 2))
        assertInv22()
    }

    // TC-OBL-05: undoing a payment reverses the movement and reopens the obligation atomically.
    @Test
    fun undoPaymentReopensAtomically() = runBlocking {
        val id = newBill()
        val movementId = pay(id).ok().value
        ops.undoObligationPayment(key(), id, dao.find(id)!!.version).ok()
        val o = dao.find(id)!!
        assertEquals(ObligationStatus.PENDING.name, o.status)
        assertEquals(today.plusDays(5).toString(), o.dueDate) // the date is kept
        assertEquals(1, o.dueRevision) // next pay cycle
        assertTrue(db.movementDao().find(movementId)!!.reversed)
        assertEquals(ReversalReason.OBLIGATION_UNDO.name, db.movementDao().reversalReason(movementId))
        assertEquals(jod(0), expenses())
        assertNull(dao.activeSettlement(id))
        // The undone payment is history, not a deleted item: it cannot be "restored" into a duplicate.
        assertEquals(Outcome.Err(OpError.NotRestorable), ops.restoreMovement(key(), movementId))
        // Paying again uses a fresh key and records a new movement.
        val second = pay(id, amount = 44_000).ok()
        assertFalse(second.replayed)
        assertEquals(jod(44_000), expenses())
        assertInv22()
        assertEquals(Outcome.Err(OpError.Rule(DomainError.InvalidTransition(ObligationStatus.PENDING, ObligationEvent.UNDO_PAYMENT))),
            newBill().let { ops.undoObligationPayment(key(), it, 1) })
    }

    // 02 §11: deleting (reversing) the payment movement from the ledger reopens the obligation too;
    // correcting its amount keeps the obligation paid with the settlement moved to the new movement.
    @Test
    fun ledgerReversalAndCorrectionCascadeToObligation() = runBlocking {
        val a = newBill()
        val paidA = pay(a).ok().value
        ops.reverseMovement(key(), paidA, 1).ok()
        assertEquals(ObligationStatus.PENDING.name, dao.find(a)!!.status)
        assertEquals(Outcome.Err(OpError.NotRestorable), ops.restoreMovement(key(), paidA))
        assertInv22()

        val b = newBill(30_000)
        val paidB = pay(b).ok().value
        val corrected = ops.correctMovement(key(), paidB, 1,
            NewMovement(Direction.OUT, Classification.EXPENSE, bills, jod(31_500), today)).ok().value
        assertEquals(ObligationStatus.PAID.name, dao.find(b)!!.status)
        assertEquals(corrected, dao.activeSettlement(b)!!.movementId)
        assertEquals(31_500L, dao.activeSettlement(b)!!.amountMinor)
        assertEquals(jod(31_500), expenses())
        assertInv22()
    }

    // TC-OBL-06 + backlog acceptance: 36 installments from 5000.000 = 35 × 138.888 + 138.920;
    // "this and following" changes only unpaid installments.
    @Test
    fun installmentSeriesRemainderAndThisAndFollowing() = runBlocking {
        val seriesId = ops.createInstallmentSeries(key(), NewInstallmentSeries("Car loan", jod(5_000_000), amountIsTotal = true,
            count = 36, frequency = SeriesFrequency.MONTHLY, firstDueDate = LocalDate.of(2026, 10, 31), categoryId = bills)).ok().value
        val items = dao.bySeries(seriesId)
        assertEquals(36, items.size)
        assertEquals((1..36).toList(), items.map { it.seriesIndex })
        assertTrue(items.dropLast(1).all { it.expectedAmountMinor == 138_888L })
        assertEquals(138_920L, items.last().expectedAmountMinor)
        assertEquals(5_000_000L, items.sumOf { it.expectedAmountMinor })
        assertEquals(listOf("2026-10-31", "2026-11-30", "2026-12-31"), items.take(3).map { it.dueDate })
        assertTrue(items.all { it.type == "INSTALLMENT" && it.status == "PENDING" })
        assertEquals(138_888L, dao.findSeries(seriesId)!!.amountMinor)

        val billSeriesId = ops.createInstallmentSeries(key(), NewInstallmentSeries("Electricity", jod(120_000), amountIsTotal = false,
            count = 3, frequency = SeriesFrequency.MONTHLY, firstDueDate = LocalDate.of(2026, 10, 10), categoryId = bills,
            type = app.daftar.domain.obligation.ObligationType.BILL)).ok().value
        val billsInSeries = dao.bySeries(billSeriesId)
        assertEquals(listOf("BILL", "BILL", "BILL"), billsInSeries.map { it.type })
        assertEquals(listOf(120_000L, 120_000L, 120_000L), billsInSeries.map { it.expectedAmountMinor })
        assertEquals(listOf("2026-10-10", "2026-11-10", "2026-12-10"), billsInSeries.map { it.dueDate })
        assertEquals("BILL", dao.findSeries(billSeriesId)!!.type)

        pay(items[0].id).ok()
        pay(items[1].id).ok()
        ops.updateSeriesAmountFrom(key(), seriesId, fromIndex = 1, amount = jod(150_000)).ok()
        val after = dao.bySeries(seriesId)
        assertEquals(listOf(138_888L, 138_888L), after.take(2).map { it.expectedAmountMinor }) // paid: untouched
        assertTrue(after.drop(2).all { it.expectedAmountMinor == 150_000L })
        assertEquals(jod(277_776), expenses())

        assertEquals(Outcome.Err(OpError.Rule(DomainError.InvalidSeriesCount)),
            ops.createInstallmentSeries(key(), NewInstallmentSeries("Too long", jod(1_000), false, 121, SeriesFrequency.WEEKLY, today, bills)))
        assertEquals(Outcome.Err(OpError.Rule(DomainError.DueDateTooFar)),
            ops.createInstallmentSeries(key(), NewInstallmentSeries("Far", jod(1_000), false, 120, SeriesFrequency.MONTHLY, today.plusYears(5), bills)))
        assertInv22()
    }

    @Test
    fun inputValidation() = runBlocking {
        assertEquals(Outcome.Err(OpError.Rule(DomainError.CategoryKindMismatch)),
            ops.createObligation(key(), NewObligation(ObligationType.BILL, "x", jod(1), "sys.income.salary", today)))
        assertEquals(Outcome.Err(OpError.CurrencyNotEnabled),
            ops.createObligation(key(), NewObligation(ObligationType.BILL, "x", Money(1, Currency.USD), bills, today)))
        assertEquals(Outcome.Err(OpError.CategoryUnavailable),
            ops.createObligation(key(), NewObligation(ObligationType.BILL, "x", jod(1), "nope", today)))
        val id = newBill()
        assertEquals(Outcome.Err(OpError.Rule(DomainError.CurrencyMismatch(Currency.JOD, Currency.USD))),
            dao.find(id)!!.let { ops.payObligation(id, it.dueRevision, it.version, Money(100, Currency.USD), today) })
        assertEquals(Outcome.Err(OpError.Rule(DomainError.FutureEffectiveDate)),
            dao.find(id)!!.let { ops.payObligation(id, it.dueRevision, it.version, jod(100), today.plusDays(1)) })
        assertEquals(Outcome.Err(OpError.StaleVersion), ops.payObligation(id, 0, 99, jod(100), today))
        assertEquals(0, db.movementDao().count())
    }

    // Defence in depth: the database refuses writes that would break INV-22 or rewrite history.
    @Test
    fun triggersGuardSettlementInvariants() = runBlocking {
        val open = newBill()
        val paid = newBill()
        val movementId = pay(paid).ok().value
        val w = db.openHelper.writableDatabase
        fun rejected(sql: String) {
            try {
                w.execSQL(sql); fail("should be rejected: $sql")
            } catch (expected: Exception) {
            }
        }
        rejected("UPDATE obligation SET status = 'PAID' WHERE id = '$open'") // PAID without a settlement
        rejected("UPDATE obligation SET status = 'CANCELLED' WHERE id = '$paid'") // live settlement but not PAID
        rejected("""INSERT INTO obligation_settlement (id, obligation_id, movement_id, amount_minor, created_at, reversed_at, operation_key)
            VALUES ('s2', '$paid', '$movementId', 1, 0, NULL, 'k-s2')""") // second live settlement
        rejected("UPDATE obligation_settlement SET amount_minor = 1 WHERE obligation_id = '$paid'")
        rejected("UPDATE obligation_settlement SET reversed_at = NULL WHERE obligation_id = '$paid'")
        rejected("DELETE FROM obligation_settlement WHERE obligation_id = '$paid'")
        rejected("DELETE FROM obligation WHERE id = '$paid'")
        rejected("UPDATE obligation SET expected_amount_minor = 5 WHERE id = '$paid'") // paid amounts never change
        rejected("UPDATE obligation SET expected_amount_minor = 0 WHERE id = '$open'")
        rejected("""INSERT INTO obligation (id, type, title, expected_amount_minor, currency, category_id, due_date, original_due_date,
            due_revision, status, series_id, series_index, reminder_offsets, note, created_at, cancelled_at, version)
            VALUES ('bad', 'BILL', 't', 100, 'JOD', '$bills', '2026-10-20', '2026-10-20', 0, 'PAID', NULL, NULL, 0, NULL, 0, NULL, 1)""")
        ops.postponeObligation(key(), open, 1, today.plusDays(9)).ok()
        rejected("DELETE FROM due_date_change")
        rejected("UPDATE due_date_change SET new_date = '2030-01-01'")
        assertInv22()
    }
}
