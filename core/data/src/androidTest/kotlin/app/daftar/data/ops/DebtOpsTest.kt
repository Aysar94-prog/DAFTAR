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
import app.daftar.domain.debt.DebtRules
import app.daftar.domain.debt.DebtStatus
import app.daftar.domain.debt.OriginationType
import app.daftar.domain.metrics.FlowMetrics
import app.daftar.domain.metrics.FlowTotals
import app.daftar.domain.metrics.Period
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.time.AppClock
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID
import kotlin.random.Random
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

/** M04-P01 on the real encrypted database: debts, settlements, applications, cascades and triggers. */
@RunWith(AndroidJUnit4::class)
class DebtOpsTest {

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
    private val food = "sys.expense.food"
    private val sales = "sys.income.sales"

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
        ops.enableCurrency(Currency.USD, makeDefault = false)
        assertTrue(db.categoryDao().find(sales) != null)
    }

    @After
    fun tearDown() {
        db.close()
        reset()
    }

    private fun key() = "UI:${UUID.randomUUID()}"
    private fun jod(minor: Long) = Money(minor, Currency.JOD)
    private val dao get() = db.debtDao()

    private fun <T> Outcome<OpResult<T>, OpError>.ok(): OpResult<T> {
        if (this is Outcome.Err) fail("expected Ok but was $error")
        return (this as Outcome.Ok).value
    }

    private suspend fun debt(type: OriginationType, amount: Long = 100_000, category: String? = null, pre: Boolean = false, name: String = "Ali") =
        ops.createDebt(key(), NewDebt(type, name, jod(amount), today, categoryId = category, preExisting = pre)).ok().value

    private suspend fun settle(id: String, amount: Long) = ops.settleDebt(key(), id, dao.find(id)!!.version, jod(amount), today)

    private suspend fun totals(): FlowTotals = repo.totals(october)[Currency.JOD] ?: FlowMetrics.totals(emptyList(), Currency.JOD, october)
    private suspend fun balance(): Money = repo.recordedBalances(today).getValue(Currency.JOD)

    /** The five AE columns as a list: balance, income, total in, expense, total out. */
    private suspend fun five(): List<Money> = totals().let { listOf(balance(), it.income, it.totalIn, it.expense, it.totalOut) }

    private suspend fun assertDebt(id: String, remaining: Long, status: DebtStatus) {
        val d = dao.find(id)!!
        assertEquals(remaining, d.remainingCachedMinor)
        assertEquals(status.name, d.statusCached)
    }

    /** INV-11/12 on every debt. */
    private suspend fun assertDebtInvariants() {
        for (d in dao.all()) {
            val live = dao.settlements(d.id).filter { it.reversedAt == null }.sumOf { it.amountMinor }
            assertTrue("INV-11 ${d.id}", live <= d.originalAmountMinor)
            assertEquals("INV-12 ${d.id}", d.originalAmountMinor - live, d.remainingCachedMinor)
            val c = requireNotNull(Currency.fromCode(d.currency))
            assertEquals("status ${d.id}", DebtRules.status(Money(d.originalAmountMinor, c), Money(d.remainingCachedMinor, c),
                d.statusCached == DebtStatus.CLOSED_MANUALLY.name).name, d.statusCached)
        }
    }

    // AE-01: lend 100, receive 100 back — principal both ways, never income.
    @Test
    fun ae01LendThenCollect() = runBlocking {
        val id = debt(OriginationType.CASH_LENT)
        assertEquals(listOf(jod(-100_000), jod(0), jod(0), jod(0), jod(100_000)), five()) // T01 acceptance: balance −100, expense 0
        settle(id, 100_000).ok()
        assertEquals(listOf(jod(0), jod(0), jod(100_000), jod(0), jod(100_000)), five())
        assertDebt(id, 0, DebtStatus.CLOSED)
        assertDebtInvariants()
    }

    // AE-02: borrow 100, repay 100 — never income, never expense.
    @Test
    fun ae02BorrowThenRepay() = runBlocking {
        val id = debt(OriginationType.CASH_BORROWED)
        settle(id, 100_000).ok()
        assertEquals(listOf(jod(0), jod(0), jod(100_000), jod(0), jod(100_000)), five())
        assertDebt(id, 0, DebtStatus.CLOSED)
    }

    // AE-03: credit purchase 100 settled once — one movement, an expense of 100.
    @Test
    fun ae03CreditPurchaseSettledOnce() = runBlocking {
        val id = debt(OriginationType.CREDIT_PURCHASE, category = food)
        assertEquals(0, db.movementDao().count())
        val k = key()
        ops.settleDebt(k, id, 1, jod(100_000), today).ok()
        assertTrue(ops.settleDebt(k, id, 1, jod(100_000), today).ok().replayed) // same key: no second movement
        assertEquals(listOf(jod(-100_000), jod(0), jod(0), jod(100_000), jod(100_000)), five())
        assertEquals(1, db.movementDao().count())
        assertDebt(id, 0, DebtStatus.CLOSED)
    }

    // TC-DEBT-01 + TC-DEBT-04: origination movements per type; pre-existing loans move nothing.
    @Test
    fun originationPerTypeAndPreExisting() = runBlocking {
        val lent = debt(OriginationType.CASH_LENT, 10_000)
        val borrowed = debt(OriginationType.CASH_BORROWED, 20_000)
        val sale = debt(OriginationType.CREDIT_SALE, 30_000, category = sales)
        val pre = debt(OriginationType.CASH_LENT, 40_000, pre = true)
        val lentMovement = db.movementDao().find(dao.find(lent)!!.originationMovementId!!)!!
        assertEquals(Classification.PRINCIPAL_OUT.name, lentMovement.classification)
        assertEquals("DEBT_ORIGINATION", lentMovement.sourceType)
        assertEquals(Classification.PRINCIPAL_IN.name, db.movementDao().find(dao.find(borrowed)!!.originationMovementId!!)!!.classification)
        assertNull(dao.find(sale)!!.originationMovementId)
        assertNull(dao.find(pre)!!.originationMovementId)
        assertEquals(2, db.movementDao().count())
        assertEquals(jod(10_000), balance()) // −10 + 20; the sale and the pre-existing loan move nothing
        // A credit sale is collected as income (02 §7.1).
        val m = settle(sale, 30_000).ok().value
        assertEquals(Classification.INCOME.name, db.movementDao().find(m)!!.classification)
        assertEquals(jod(30_000), totals().income)
        // The pre-existing loan settles as principal, never income (DR-24).
        assertEquals(Classification.PRINCIPAL_IN.name, db.movementDao().find(settle(pre, 40_000).ok().value)!!.classification)
        assertEquals(Outcome.Err(OpError.Rule(DomainError.CategoryRequired)), ops.createDebt(key(), NewDebt(OriginationType.CREDIT_SALE, "x", jod(1), today)))
        assertEquals(Outcome.Err(OpError.Rule(DomainError.CategoryKindMismatch)),
            ops.createDebt(key(), NewDebt(OriginationType.CREDIT_SALE, "x", jod(1), today, categoryId = food)))
        assertEquals(Outcome.Err(OpError.Rule(DomainError.PreExistingOnlyForCash)),
            ops.createDebt(key(), NewDebt(OriginationType.CREDIT_PURCHASE, "x", jod(1), today, categoryId = food, preExisting = true)))
        assertEquals(Outcome.Err(OpError.Rule(DomainError.CounterpartyRequired)), ops.createDebt(key(), NewDebt(OriginationType.CASH_LENT, " ", jod(1), today)))
        assertDebtInvariants()
    }

    // TC-DEBT-02/03/05: partial payments, then closed; overpayment and currency mismatch refused.
    @Test
    fun partialPaymentsOverpaymentAndCurrency() = runBlocking {
        val id = debt(OriginationType.CASH_BORROWED, 100_000)
        settle(id, 30_000).ok()
        assertDebt(id, 70_000, DebtStatus.PARTIALLY_PAID)
        assertEquals(Outcome.Err(OpError.Rule(DomainError.Overpayment)), settle(id, 70_001))
        assertEquals(Outcome.Err(OpError.Rule(DomainError.CurrencyMismatch(Currency.JOD, Currency.USD))),
            ops.settleDebt(key(), id, dao.find(id)!!.version, Money(1_000, Currency.USD), today))
        assertEquals(Outcome.Err(OpError.StaleVersion), ops.settleDebt(key(), id, 1, jod(1), today))
        settle(id, 70_000).ok()
        assertDebt(id, 0, DebtStatus.CLOSED)
        assertEquals(Outcome.Err(OpError.Rule(DomainError.DebtClosed)), settle(id, 1))
        assertEquals(3, db.movementDao().count())
        assertDebtInvariants()
    }

    // TC-DEBT-06 / DR-28 / AE-12 shape: applying an existing payment, with confirmed reclassification.
    @Test
    fun applyExistingMovementWithReclassification() = runBlocking {
        val id = debt(OriginationType.CREDIT_PURCHASE, 60_000, category = food)
        val m = ops.recordMovement(key(), NewMovement(Direction.OUT, Classification.OTHER_OUTFLOW, null, jod(60_000), today)).ok().value
        val before = five()
        assertEquals(Outcome.Err(OpError.Rule(DomainError.ReclassificationRequired(Classification.EXPENSE))),
            ops.applyMovementToDebt(key(), id, 1, m, jod(60_000)))
        assertEquals(before, five()) // refused: nothing changed
        assertDebt(id, 60_000, DebtStatus.ACTIVE)
        ops.applyMovementToDebt(key(), id, 1, m, jod(60_000), confirmReclassification = true).ok()
        assertDebt(id, 0, DebtStatus.CLOSED)
        assertEquals(Classification.EXPENSE.name, db.movementDao().find(m)!!.classification)
        assertEquals("DEBT_APPLY", db.movementDao().classificationHistory(m).single().trigger)
        val after = five()
        assertEquals(before[0], after[0]) // balance unchanged: no new money
        assertEquals(before[4], after[4]) // total out unchanged
        assertEquals(before[3] + jod(60_000), after[3]) // expense counted exactly once
        assertEquals(1, db.movementDao().count())

        // An inflow with the wrong meaning cannot be reclassified (DR-20) and is refused.
        val lent = debt(OriginationType.CASH_LENT, 5_000)
        val income = ops.recordMovement(key(), NewMovement(Direction.IN, Classification.INCOME, "sys.income.salary", jod(5_000), today)).ok().value
        assertEquals(Outcome.Err(OpError.Rule(DomainError.IncompatibleClassification(Direction.IN, Classification.INCOME))),
            ops.applyMovementToDebt(key(), lent, 1, income, jod(5_000), confirmReclassification = true))
        // Direction must match; and a debt's own origination is never applied elsewhere (DR-27).
        assertEquals(Outcome.Err(OpError.Rule(DomainError.DirectionMismatch)), ops.applyMovementToDebt(key(), lent, 1, m, jod(1)))
        assertEquals(Outcome.Err(OpError.Rule(DomainError.InconsistentLink)),
            ops.applyMovementToDebt(key(), id, dao.find(id)!!.version, dao.find(lent)!!.originationMovementId!!, jod(1)))
        assertDebtInvariants()
    }

    // INV-19: one payment shared by two debts, never beyond its amount; one live application per pair.
    @Test
    fun onePaymentAcrossTwoDebts() = runBlocking {
        val a = debt(OriginationType.CREDIT_PURCHASE, 60_000, category = food, name = "A")
        val b = debt(OriginationType.CREDIT_PURCHASE, 60_000, category = food, name = "B")
        val m = ops.recordMovement(key(), NewMovement(Direction.OUT, Classification.EXPENSE, food, jod(100_000), today)).ok().value
        ops.applyMovementToDebt(key(), a, 1, m, jod(60_000)).ok()
        assertEquals(Outcome.Err(OpError.Rule(DomainError.ExceedsMovementAmount)), ops.applyMovementToDebt(key(), b, 1, m, jod(40_001)))
        ops.applyMovementToDebt(key(), b, 1, m, jod(40_000)).ok()
        assertDebt(a, 0, DebtStatus.CLOSED)
        assertDebt(b, 20_000, DebtStatus.PARTIALLY_PAID)
        assertEquals(jod(100_000), totals().expense) // applying never adds expense
        assertDebtInvariants()
    }

    // INV-23: reversing a settlement movement restores the debt; corrections carry settlements along;
    // an origination cannot be reversed alone; reversed settlement movements are not "restorable".
    @Test
    fun reversalAndCorrectionCascade() = runBlocking {
        val id = debt(OriginationType.CASH_BORROWED, 100_000)
        val pay = settle(id, 40_000).ok().value
        ops.reverseMovement(key(), pay, 1).ok()
        assertDebt(id, 100_000, DebtStatus.ACTIVE)
        assertEquals(Outcome.Err(OpError.NotRestorable), ops.restoreMovement(key(), pay))
        assertEquals(Outcome.Err(OpError.Rule(DomainError.InconsistentLink)),
            ops.reverseMovement(key(), dao.find(id)!!.originationMovementId!!, 1))

        val pay2 = settle(id, 30_000).ok().value
        val corrected = ops.correctMovement(key(), pay2, 1, NewMovement(Direction.OUT, Classification.PRINCIPAL_OUT, null, jod(35_000), today)).ok().value
        assertDebt(id, 70_000, DebtStatus.PARTIALLY_PAID) // settlement moved to the corrected movement (still 30)
        assertEquals(corrected, dao.settlements(id).single { it.reversedAt == null }.movementId)
        val changedMeaning = ops.correctMovement(key(), corrected, 1, NewMovement(Direction.OUT, Classification.OTHER_OUTFLOW, null, jod(35_000), today)).ok().value
        assertDebt(id, 100_000, DebtStatus.ACTIVE) // no longer principal: the debt gets its 30 back
        assertTrue(dao.settlements(id).none { it.reversedAt == null && it.movementId == changedMeaning })
        assertDebtInvariants()
    }

    // OQ-07: manual close with a reason; no movement; settling is refused afterwards.
    @Test
    fun manualClose() = runBlocking {
        val id = debt(OriginationType.CASH_LENT, 50_000)
        settle(id, 10_000).ok()
        val before = five()
        assertEquals(Outcome.Err(OpError.Rule(DomainError.ReasonRequired)), ops.closeDebtManually(key(), id, 2, ""))
        ops.closeDebtManually(key(), id, 2, "مسامحة").ok()
        assertDebt(id, 40_000, DebtStatus.CLOSED_MANUALLY)
        assertEquals("مسامحة", dao.find(id)!!.manualCloseReason)
        assertEquals(before, five())
        assertEquals(Outcome.Err(OpError.Rule(DomainError.DebtClosed)), settle(id, 1))
        assertDebtInvariants()
    }

    // TC-FIN-CRASH-01 for debts: a crash after any write leaves nothing; the retry succeeds once.
    @Test
    fun crashAfterAnyWriteLeavesNoTraceAndRetrySucceeds() = runBlocking {
        suspend fun snapshot(): List<Any?> = listOf(dao.all(), db.movementDao().count(),
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM debt_settlement").use { it.moveToFirst(); it.getInt(0) },
            db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM operation_log").use { it.moveToFirst(); it.getInt(0) },
            db.movementDao().all().map { it.classification }, five())

        suspend fun crashThenRetry(point: String, run: suspend () -> Outcome<OpResult<String>, OpError>) {
            val before = snapshot()
            faultAt = point
            try {
                run(); fail("expected injected crash at $point")
            } catch (expected: InjectedCrash) {
            } finally {
                faultAt = null
            }
            assertEquals("partial state after crash at $point", before, snapshot())
            assertFalse(run().ok().replayed)
            assertTrue(run().ok().replayed)
            assertDebtInvariants()
        }

        key().let { k -> crashThenRetry("movement") { ops.createDebt(k, NewDebt(OriginationType.CASH_LENT, "A", jod(9_000), today)) } }
        key().let { k -> crashThenRetry("debt") { ops.createDebt(k, NewDebt(OriginationType.CASH_LENT, "B", jod(9_000), today)) } }
        for (point in listOf("debt-settlement", "debt-refresh", "operation-log")) {
            val id = debt(OriginationType.CASH_BORROWED, 10_000)
            val k = key()
            crashThenRetry(point) { ops.settleDebt(k, id, 1, jod(4_000), today) }
        }
        for (point in listOf("debt-reclassify", "debt-apply")) {
            val id = debt(OriginationType.CREDIT_PURCHASE, 10_000, category = food)
            val m = ops.recordMovement(key(), NewMovement(Direction.OUT, Classification.OTHER_OUTFLOW, null, jod(10_000), today)).ok().value
            val k = key()
            crashThenRetry(point) { ops.applyMovementToDebt(k, id, 1, m, jod(10_000), confirmReclassification = true) }
        }
        val id = debt(OriginationType.CASH_BORROWED, 10_000)
        val pay = settle(id, 5_000).ok().value
        key().let { k -> crashThenRetry("debt-refresh") { ops.reverseMovement(k, pay, 1) } }
        assertDebt(id, 10_000, DebtStatus.ACTIVE)
    }

    // Defence in depth: the database refuses debt writes that would break the rules.
    @Test
    fun triggersGuardDebtInvariants() = runBlocking {
        val id = debt(OriginationType.CASH_BORROWED, 10_000)
        val pay = settle(id, 4_000).ok().value
        val w = db.openHelper.writableDatabase
        fun rejected(sql: String) {
            try {
                w.execSQL(sql); fail("should be rejected: $sql")
            } catch (expected: Exception) {
            }
        }
        val cols = "(id, direction, origination_type, counterparty_name, original_amount_minor, currency, debt_date, due_date, description, " +
            "category_id, pre_existing, origination_movement_id, remaining_cached_minor, status_cached, manual_close_reason, reminder_offsets, created_at, version)"
        rejected("INSERT INTO debt $cols VALUES ('x','PAYABLE','CASH_LENT','A',100,'JOD','2026-10-01',NULL,NULL,NULL,1,NULL,100,'ACTIVE',NULL,0,0,1)")
        rejected("INSERT INTO debt $cols VALUES ('y','PAYABLE','CASH_BORROWED','A',100,'JOD','2026-10-01',NULL,NULL,NULL,0,NULL,100,'ACTIVE',NULL,0,0,1)")
        rejected("INSERT INTO debt $cols VALUES ('z','PAYABLE','CASH_BORROWED','A',100,'JOD','2026-10-01',NULL,NULL,NULL,1,NULL,50,'ACTIVE',NULL,0,0,1)")
        rejected("UPDATE debt SET original_amount_minor = 1 WHERE id = '$id'")
        rejected("UPDATE debt SET remaining_cached_minor = 10000 WHERE id = '$id'") // INV-12
        rejected("UPDATE debt SET status_cached = 'CLOSED' WHERE id = '$id'")
        rejected("DELETE FROM debt WHERE id = '$id'")
        val other = ops.recordMovement(key(), NewMovement(Direction.OUT, Classification.PRINCIPAL_OUT, null, jod(9_000), today)).ok().value
        rejected("INSERT INTO debt_settlement VALUES ('s1','$id','$other',7000,0,NULL,'k1')") // INV-11: 4 + 7 > 10
        rejected("INSERT INTO debt_settlement VALUES ('s2','$id','$pay',1,0,NULL,'k2')") // same (debt, movement) twice
        rejected("UPDATE debt_settlement SET amount_minor = 1 WHERE debt_id = '$id'")
        rejected("DELETE FROM debt_settlement WHERE debt_id = '$id'")
        assertDebt(id, 6_000, DebtStatus.PARTIALLY_PAID)
    }

    // Property test: random debts, settlements, applications and reversals keep INV-11/12/19 and the
    // SQL totals equal to the domain formulas (INV-06..10).
    @Test
    fun randomDebtHistoriesKeepInvariants() = runBlocking {
        val rnd = Random(4)
        val types = OriginationType.entries
        repeat(300) { step ->
            val all = dao.all()
            when (rnd.nextInt(10)) {
                in 0..2 -> {
                    val t = types[rnd.nextInt(types.size)]
                    val cat = when (t) { OriginationType.CREDIT_SALE -> sales; OriginationType.CREDIT_PURCHASE -> food; else -> null }
                    ops.createDebt(key(), NewDebt(t, "P$step", jod(rnd.nextLong(1_000, 200_000)), today.minusDays(rnd.nextLong(0, 10)),
                        categoryId = cat, preExisting = t.isCash && rnd.nextInt(4) == 0)).ok()
                }
                in 3..5 -> all.filter { it.statusCached == "ACTIVE" || it.statusCached == "PARTIALLY_PAID" }.randomOrNull(rnd)?.let { d ->
                    val amount = rnd.nextLong(1, d.remainingCachedMinor + 2) // sometimes 1 too many
                    val r = ops.settleDebt(key(), d.id, d.version, jod(amount), today)
                    if (amount > d.remainingCachedMinor) assertEquals(Outcome.Err(OpError.Rule(DomainError.Overpayment)), r) else r.ok()
                }
                in 6..7 -> all.filter { it.direction == "PAYABLE" && it.statusCached != "CLOSED" && it.statusCached != "CLOSED_MANUALLY" }
                    .randomOrNull(rnd)?.let { d ->
                        val m = ops.recordMovement(key(), NewMovement(Direction.OUT, Classification.OTHER_OUTFLOW, null,
                            jod(rnd.nextLong(1, 50_000)), today)).ok().value
                        val amount = minOf(d.remainingCachedMinor, rnd.nextLong(1, 50_000))
                        val r = ops.applyMovementToDebt(key(), d.id, d.version, m, jod(amount), confirmReclassification = true)
                        if (r is Outcome.Err) assertEquals(OpError.Rule(DomainError.ExceedsMovementAmount), r.error)
                    }
                else -> db.movementDao().all().filter { !it.reversed && it.sourceType != "DEBT_ORIGINATION" }.randomOrNull(rnd)?.let { m ->
                    ops.reverseMovement(key(), m.id, m.version).ok()
                }
            }
            assertDebtInvariants()
            val domain = db.movementDao().all().map { it.toDomain() }
            val expected = FlowMetrics.totalsByCurrency(domain, october).filterValues { it.totalIn.minor != 0L || it.totalOut.minor != 0L }
            assertEquals("totals at step $step", expected, repo.totals(october))
            for (m in db.movementDao().all().filter { !it.reversed }) {
                assertTrue("INV-19 ${m.id}", dao.liveAppliedFromMovement(m.id) <= m.amountMinor)
            }
        }
    }
}
