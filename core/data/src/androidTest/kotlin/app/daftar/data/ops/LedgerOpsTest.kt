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
import app.daftar.domain.metrics.FlowMetrics
import app.daftar.domain.metrics.Period
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.movement.Movement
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** M02-P02 on the real encrypted database (SQLCipher + Room + triggers). */
@RunWith(AndroidJUnit4::class)
class LedgerOpsTest {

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
    private val october = Period.month(YearMonth.of(2026, 10))
    private val today = LocalDate.of(2026, 10, 13)
    private val food = "sys.expense.food"
    private val salary = "sys.income.salary"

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
    }

    @After
    fun tearDown() {
        db.close()
        reset()
    }

    private fun key() = "UI:${UUID.randomUUID()}"
    private fun jod(minor: Long) = Money(minor, Currency.JOD)

    private fun expense(minor: Long, date: LocalDate = today) =
        NewMovement(Direction.OUT, Classification.EXPENSE, food, jod(minor), date)

    private fun <T> Outcome<OpResult<T>, OpError>.ok(): OpResult<T> {
        if (this is Outcome.Err) fail("expected Ok but was $error")
        return (this as Outcome.Ok).value
    }

    private suspend fun jodTotals() = repo.totals(october)[Currency.JOD]

    private suspend fun snapshot(): List<Any?> = listOf(
        db.movementDao().count(),
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM movement_reversal").use { it.moveToFirst(); it.getInt(0) },
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM operation_log").use { it.moveToFirst(); it.getInt(0) },
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM movement_classification_change").use { it.moveToFirst(); it.getInt(0) },
        repo.totals(october), repo.recordedBalances(today),
    )

    @Test
    fun defaultCategoriesAreSeededOnce() = runBlocking {
        assertEquals(5, db.categoryDao().active("INCOME").size)
        assertEquals(11, db.categoryDao().active("EXPENSE").size)
    }

    // TC-TXN-02: the same operation key twice -> one movement; the second call is a replay.
    @Test
    fun sameOperationKeyRecordsOnce() = runBlocking {
        val k = key()
        val first = ops.recordMovement(k, expense(12_000)).ok()
        val second = ops.recordMovement(k, expense(12_000)).ok()
        assertFalse(first.replayed)
        assertTrue(second.replayed)
        assertEquals(first.value, second.value)
        assertEquals(1, db.movementDao().count())
        assertEquals(jod(12_000), jodTotals()!!.expense)
    }

    // A refused operation leaves no key behind, so the user can fix the input and retry.
    @Test
    fun refusedOperationRollsBackTheKey() = runBlocking {
        val k = key()
        val refused = ops.recordMovement(k, expense(5_000, date = today.plusDays(1)))
        assertEquals(Outcome.Err(OpError.Rule(DomainError.FutureEffectiveDate)), refused)
        assertEquals(0, db.movementDao().count())
        assertFalse(ops.recordMovement(k, expense(5_000)).ok().replayed)
        assertEquals(1, db.movementDao().count())
    }

    @Test
    fun currencyMustBeEnabledAndCategoryActive() = runBlocking {
        val usdOnly = NewMovement(Direction.OUT, Classification.EXPENSE, food, Money(100, Currency.EUR), today)
        assertEquals(Outcome.Err(OpError.CurrencyNotEnabled), ops.recordMovement(key(), usdOnly))
        val unknownCategory = NewMovement(Direction.OUT, Classification.EXPENSE, "nope", jod(100), today)
        assertEquals(Outcome.Err(OpError.CategoryUnavailable), ops.recordMovement(key(), unknownCategory))
    }

    // Defence in depth: the database itself refuses invalid or mutated financial rows.
    @Test
    fun triggersRejectInvalidAndMutatingWrites() = runBlocking {
        val id = ops.recordMovement(key(), expense(1_000)).ok().value
        val w = db.openHelper.writableDatabase
        fun rejected(sql: String) {
            try {
                w.execSQL(sql); fail("should be rejected: $sql")
            } catch (expected: Exception) {
            }
        }
        rejected("""INSERT INTO money_movement (id, direction, classification, category_id, amount_minor, currency, effective_date,
            source_type, provenance, note, supersedes_id, operation_key, created_at, created_zone, version)
            VALUES ('x', 'OUT', 'EXPENSE', NULL, 100, 'JOD', '2026-10-01', 'MANUAL', 'USER', NULL, NULL, 'k-x', 0, 'UTC', 1)""")
        rejected("""INSERT INTO money_movement (id, direction, classification, category_id, amount_minor, currency, effective_date,
            source_type, provenance, note, supersedes_id, operation_key, created_at, created_zone, version)
            VALUES ('y', 'IN', 'EXPENSE', '$food', 100, 'JOD', '2026-10-01', 'MANUAL', 'USER', NULL, NULL, 'k-y', 0, 'UTC', 1)""")
        rejected("""INSERT INTO money_movement (id, direction, classification, category_id, amount_minor, currency, effective_date,
            source_type, provenance, note, supersedes_id, operation_key, created_at, created_zone, version)
            VALUES ('z', 'OUT', 'EXPENSE', '$salary', 100, 'JOD', '2026-10-01', 'MANUAL', 'USER', NULL, NULL, 'k-z', 0, 'UTC', 1)""")
        rejected("UPDATE money_movement SET amount_minor = 1 WHERE id = '$id'")
        rejected("UPDATE money_movement SET effective_date = '2020-01-01' WHERE id = '$id'")
        rejected("DELETE FROM money_movement WHERE id = '$id'")
        rejected("INSERT INTO user_currency (code, is_default, enabled_at) VALUES ('EUR', 1, 0)")
        rejected("DELETE FROM category WHERE id = '$food'") // INV-29: used category (FK RESTRICT)
        rejected("DELETE FROM category WHERE id = 'sys.expense.other'") // FR-CAT-04
        assertEquals(jod(1_000), jodTotals()!!.expense)
    }

    // TC-TXN-08: delete = reversal; restore brings back a new movement with the same values.
    @Test
    fun reverseAndRestore() = runBlocking {
        val id = ops.recordMovement(key(), expense(7_500)).ok().value
        ops.reverseMovement(key(), id, expectedVersion = 1).ok()
        assertEquals(jod(0), jodTotals()?.expense ?: jod(0))
        assertEquals(Outcome.Err(OpError.Rule(DomainError.AlreadyReversed)), ops.reverseMovement(key(), id, 1))
        val restored = ops.restoreMovement(key(), id).ok().value
        assertNotEquals(id, restored)
        assertEquals(jod(7_500), jodTotals()!!.expense)
        assertEquals(id, db.movementDao().find(restored)!!.supersedesId)
        assertTrue(db.movementDao().find(id)!!.reversed) // history kept
    }

    // TC-TXN-07: correcting the amount = reversal + superseding movement, atomically.
    @Test
    fun correctionKeepsHistory() = runBlocking {
        val id = ops.recordMovement(key(), expense(10_000)).ok().value
        val corrected = ops.correctMovement(key(), id, 1, expense(12_500)).ok().value
        assertEquals(jod(12_500), jodTotals()!!.expense)
        assertTrue(db.movementDao().find(id)!!.reversed)
        assertEquals(id, db.movementDao().find(corrected)!!.supersedesId)
        assertEquals(Outcome.Err(OpError.NotRestorable), ops.restoreMovement(key(), id))
        assertEquals(Outcome.Err(OpError.StaleVersion), ops.correctMovement(key(), corrected, 7, expense(1)))
    }

    // AE-08 in SQL: reclassifying OTHER_OUTFLOW 60 -> Expense moves 60 into expenses only.
    @Test
    fun reclassificationChangesOnlyTheBreakdown() = runBlocking {
        val id = ops.recordMovement(key(), NewMovement(Direction.OUT, Classification.OTHER_OUTFLOW, null, jod(60_000), today)).ok().value
        val before = jodTotals()!!
        val balanceBefore = repo.recordedBalances(today).getValue(Currency.JOD)
        ops.reclassifyMovement(key(), id, 1, Classification.EXPENSE, food).ok()
        val after = jodTotals()!!
        assertEquals(before.totalOut, after.totalOut)
        assertEquals(before.expense + jod(60_000), after.expense)
        assertEquals(before.unclassifiedOut - jod(60_000), after.unclassifiedOut)
        assertEquals(balanceBefore, repo.recordedBalances(today).getValue(Currency.JOD))
        assertEquals(1, db.movementDao().count()) // no second movement
        assertEquals(Outcome.Err(OpError.Rule(DomainError.ReclassificationNotAllowed)),
            ops.reclassifyMovement(key(), id, 2, Classification.INCOME, salary))
    }

    @Test
    fun openingBalanceIsNotAMovementAndKeepsHistory() = runBlocking {
        ops.setOpeningBalance(key(), jod(500_000), LocalDate.of(2026, 10, 1)).ok()
        ops.recordMovement(key(), expense(20_000)).ok()
        assertEquals(jod(480_000), repo.recordedBalances(today).getValue(Currency.JOD))
        assertEquals(jod(0), jodTotals()!!.totalIn) // opening balance is not money in
        ops.setOpeningBalance(key(), jod(450_000), LocalDate.of(2026, 10, 1)).ok()
        assertEquals(jod(430_000), repo.recordedBalances(today).getValue(Currency.JOD))
        val history = db.openingBalanceDao().history("JOD")
        assertEquals(listOf(null, 500_000L), history.map { it.oldAmountMinor })
        assertEquals(Money(0, Currency.USD), repo.recordedBalances(today).getValue(Currency.USD))
    }

    // TC-FIN-CRASH-01: a crash after any write of any operation leaves no partial state, and a
    // retry with the same key then succeeds exactly once.
    @Test
    fun crashAfterAnyWriteLeavesNoTraceAndRetrySucceeds() = runBlocking {
        val base = ops.recordMovement(key(), NewMovement(Direction.OUT, Classification.OTHER_OUTFLOW, null, jod(3_000), today)).ok().value
        data class Case(val point: String, val run: suspend (String) -> Outcome<OpResult<String>, OpError>)
        var version = 1
        var current = base
        val cases = listOf(
            Case("movement") { k -> ops.recordMovement(k, expense(1_000)) },
            Case("operation-log") { k -> ops.recordMovement(k, expense(1_000)) },
            Case("opening-balance") { k -> ops.setOpeningBalance(k, jod(9_000), today) },
            Case("reclassify") { k -> ops.reclassifyMovement(k, current, version, Classification.PRINCIPAL_OUT, null) },
            Case("correction-reversal") { k -> ops.correctMovement(k, current, version, expense(4_000)) },
            // After the correction, `current` is the superseding movement (the original is reversed).
            Case("reversal") { k -> ops.reverseMovement(k, current, version) },
        )
        for (case in cases) {
            val k = key()
            val before = snapshot()
            faultAt = case.point
            try {
                case.run(k)
                fail("expected injected crash at ${case.point}")
            } catch (expected: InjectedCrash) {
            } finally {
                faultAt = null
            }
            assertEquals("partial state after crash at ${case.point}", before, snapshot())
            val retry = case.run(k).ok()
            assertFalse(retry.replayed)
            assertTrue(case.run(k).ok().replayed)
            if (case.point == "reclassify") version++
            if (case.point == "correction-reversal") {
                current = retry.value; version = 1
            }
        }
        assertTrue(current.isNotEmpty())
    }

    // T03 acceptance: SQL totals equal the domain formulas on 1,000 random steps (2 currencies,
    // all classifications, reversals and reclassifications), for random periods and as-of dates.
    @Test
    fun sqlTotalsEqualDomainOnRandomLedgers() = runBlocking {
        val rnd = Random(77)
        val mirror = mutableMapOf<String, Movement>()
        val versions = mutableMapOf<String, Int>()
        val opening = mapOf(Currency.JOD to jod(rnd.nextLong(-50_000, 50_000)), Currency.USD to Money(rnd.nextLong(-50_000, 50_000), Currency.USD))
        ops.setOpeningBalance(key(), opening.getValue(Currency.JOD), LocalDate.of(2026, 1, 1)).ok()
        ops.setOpeningBalance(key(), opening.getValue(Currency.USD), LocalDate.of(2026, 1, 1)).ok()
        val start = LocalDate.of(2026, 7, 1)

        repeat(1_000) { step ->
            val action = rnd.nextInt(10)
            val live = mirror.values.filter { !it.reversed }
            when {
                action < 7 || live.isEmpty() -> {
                    val c = Classification.entries[rnd.nextInt(Classification.entries.size)]
                    val cur = if (rnd.nextBoolean()) Currency.JOD else Currency.USD
                    val input = NewMovement(c.direction, c, when (c) {
                        Classification.EXPENSE -> food; Classification.INCOME -> salary; else -> null
                    }, Money(rnd.nextLong(1, 2_000_000), cur), start.plusDays(rnd.nextLong(0, 105)))
                    val id = ops.recordMovement(key(), input).ok().value
                    mirror[id] = db.movementDao().find(id)!!.toDomain()
                    versions[id] = 1
                }
                action < 9 -> {
                    val target = live[rnd.nextInt(live.size)]
                    ops.reverseMovement(key(), target.id, versions.getValue(target.id)).ok()
                    mirror[target.id] = target.copy(reversed = true)
                }
                else -> {
                    val outflows = live.filter { it.direction == Direction.OUT }
                    if (outflows.isNotEmpty()) {
                        val target = outflows[rnd.nextInt(outflows.size)]
                        val to = listOf(Classification.EXPENSE, Classification.PRINCIPAL_OUT, Classification.OTHER_OUTFLOW)[rnd.nextInt(3)]
                        ops.reclassifyMovement(key(), target.id, versions.getValue(target.id), to, if (to == Classification.EXPENSE) food else null).ok()
                        versions[target.id] = versions.getValue(target.id) + 1
                        mirror[target.id] = db.movementDao().find(target.id)!!.toDomain()
                    }
                }
            }
            val from = start.plusDays(rnd.nextLong(0, 100))
            val period = Period(from, from.plusDays(rnd.nextLong(0, 40)))
            val expected = FlowMetrics.totalsByCurrency(mirror.values, period).filterValues { it.totalIn.minor != 0L || it.totalOut.minor != 0L }
            assertEquals("totals at step $step", expected, repo.totals(period))
            val asOf = start.plusDays(rnd.nextLong(0, 110))
            for (c in listOf(Currency.JOD, Currency.USD)) {
                assertEquals("balance $c at step $step",
                    FlowMetrics.recordedBalance(opening.getValue(c), mirror.values, c, asOf),
                    repo.recordedBalances(asOf).getValue(c))
            }
        }
    }
}
