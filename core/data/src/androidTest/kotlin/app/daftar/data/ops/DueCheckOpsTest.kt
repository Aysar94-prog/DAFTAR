package app.daftar.data.ops

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.daftar.data.db.*
import app.daftar.data.repository.LedgerRepository
import app.daftar.data.security.KeystoreWrapper
import app.daftar.domain.Outcome
import app.daftar.domain.check.*
import app.daftar.domain.debt.OriginationType
import app.daftar.domain.metrics.Period
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.time.AppClock
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DueCheckOpsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keystore = KeystoreWrapper()
    private val keyFile get() = File(context.noBackupFilesDir, "test-auto/db.wrapped")
    private lateinit var db: AppDatabase
    private lateinit var ops: FinancialOps
    private lateinit var repo: LedgerRepository
    private var instant = Instant.parse("2026-10-14T10:00:00Z")
    private var zone = ZoneId.of("UTC")
    private val clock = object : AppClock { override fun now() = instant; override fun zone() = zone }
    private val today get() = clock.today()
    private var faultAt: String? = null
    private var faultNumber = 1
    private var faultHits = 0
    private class InjectedCrash : RuntimeException()
    private fun key() = "UI:${UUID.randomUUID()}"
    private fun money(n: Long = 60000) = Money(n, Currency.JOD)
    private val checks get() = db.checkDao()
    private fun <T> Outcome<OpResult<T>, OpError>.ok(): OpResult<T> {
        assertTrue("Expected Ok: $this", this is Outcome.Ok)
        return (this as Outcome.Ok).value
    }
    private fun reset() {
        context.deleteDatabase(AppDatabase.FILE_NAME)
        keyFile.parentFile?.deleteRecursively()
        keystore.deleteKey(KeystoreWrapper.ALIAS_DB_PASSPHRASE)
    }
    @Before fun setUp() = runBlocking {
        reset()
        db = (DatabaseOpener(context, DbKeyProvider(keystore, keyFile, context.getDatabasePath(AppDatabase.FILE_NAME))).open() as DatabaseState.Ready).database
        ops = FinancialOps(db, clock) { point -> if (point == faultAt && ++faultHits == faultNumber) throw InjectedCrash() }
        repo = LedgerRepository(db)
        ops.enableCurrency(Currency.JOD, true)
    }
    @After fun tearDown() { db.close(); reset() }
    private fun fields(due: LocalDate = today.plusDays(1), purpose: CheckPurpose = CheckPurpose.OTHER_PAYMENT,
        amount: Money = money()) = CheckFields(key(), amount, due, purpose, purpose.classification,
        if (purpose == CheckPurpose.EXPENSE) "sys.expense.food" else null)
    private suspend fun active(f: CheckFields = fields()): String {
        val id = ops.createCheckDraft(key()).ok().value
        ops.activateCheck(key(), id, 1, f).ok()
        return id
    }
    private fun nextDay() { instant = instant.plusSeconds(86400) }
    private suspend fun payment(id: String) = db.movementDao().find(checks.liveSettlement(id)!!.movementId)!!
    private suspend fun breakLegacy(id: String, assignment: String) {
        val sql = db.openHelper.writableDatabase
        sql.execSQL("DROP TRIGGER check_fields_update")
        try { sql.execSQL("UPDATE check_instrument SET $assignment WHERE id = ?", arrayOf(id)) }
        finally { Triggers.apply(sql) }
    }

    @Test fun dueTodayAndOverdueActivationPostExactlyOneAssumedExpense(): Unit = runBlocking {
        val id = active(fields(today, CheckPurpose.EXPENSE))
        val row = checks.find(id)!!; val movement = payment(id)
        assertEquals("PAID", row.status); assertEquals("AUTO_ASSUMED", movement.provenance)
        assertEquals(today.toString(), movement.effectiveDate); assertEquals(zone.id, row.processedZone)
        val t = repo.totals(Period.month(YearMonth.from(today)))[Currency.JOD]!!
        assertEquals(60000L, t.expense.minor); assertEquals(60000L, t.totalOut.minor)
        assertEquals(-60000L, repo.recordedBalances(today)[Currency.JOD]!!.minor)
        assertTrue(ops.reconcileDueChecks().paidCheckIds.isEmpty())
        assertEquals(1, db.movementDao().all().size)
        assertNotNull(db.operationLogDao().find(checkAutoPayKey(id, row.dueRevision)))
        val overdue = active(fields(today.minusDays(5)))
        assertEquals(today.minusDays(5).toString(), payment(overdue).effectiveDate)
    }

    @Test fun twoWorkersAndConcurrentPostponeCannotDoublePay(): Unit = runBlocking {
        repeat(6) {
            val id = active(); nextDay()
            val oldVersion = checks.find(id)!!.version
            coroutineScope {
                val workers = List(2) { async(Dispatchers.Default) { FinancialOps(db, clock).reconcileDueChecks() } }
                val change = async(Dispatchers.Default) {
                    ops.changeCheckStatus(key(), id, oldVersion, CheckEvent.POSTPONE, today.plusDays(30))
                }
                workers.awaitAll(); change.await().ok()
            }
            assertEquals("POSTPONED", checks.find(id)!!.status)
            assertNull(checks.liveSettlement(id))
            val settlements = checks.settlements(id)
            assertTrue(settlements.size <= 1)
            settlements.forEach { assertTrue(db.movementDao().find(it.movementId)!!.reversed) }
        }
        assertEquals(0L, repo.recordedBalances(today)[Currency.JOD]!!.minor)
    }

    @Test fun confirmingAssumedPaymentChangesOnlyProvenanceAndIsReplayable(): Unit = runBlocking {
        val id = active(); nextDay(); ops.reconcileDueChecks()
        val before = payment(id); val version = checks.find(id)!!.version; val k = key()
        assertEquals(before.id, ops.confirmAssumedPayment(k, id, version).ok().value)
        assertTrue(ops.confirmAssumedPayment(k, id, version).ok().replayed)
        val after = payment(id)
        assertEquals(before.id, after.id); assertEquals(before.amountMinor, after.amountMinor)
        assertEquals("USER_CONFIRMED", after.provenance); assertEquals(1, db.movementDao().all().size)
        assertTrue(ops.changeCheckStatus(key(), id, checks.find(id)!!.version, CheckEvent.POSTPONE, today.plusDays(3)) is Outcome.Err)
        try { db.openHelper.writableDatabase.execSQL("UPDATE money_movement SET provenance='AUTO_ASSUMED' WHERE id=?", arrayOf(after.id)); fail("downgrade accepted") }
        catch (_: Exception) { }
    }

    @Test fun reversingPaidCheckRestoresAppliedDebtAtomicallyForEveryException(): Unit = runBlocking {
        for (event in listOf(CheckEvent.RETURN, CheckEvent.CANCEL, CheckEvent.POSTPONE)) {
            val debt = ops.createDebt(key(), NewDebt(OriginationType.CASH_BORROWED, "test", money(100000), today)).ok().value
            val id = active(fields(purpose = CheckPurpose.LOAN_PRINCIPAL_REPAYMENT, amount = money(100000)))
            ops.linkDebtCheck(key(), debt, id, CheckLinkType.COVERS, money(100000)).ok()
            nextDay(); ops.reconcileDueChecks()
            assertEquals(100000L, db.debtDao().find(debt)!!.remainingCachedMinor)
            val m = payment(id)
            ops.applyMovementToDebt(key(), debt, db.debtDao().find(debt)!!.version, m.id, money(100000)).ok()
            assertEquals(0L, db.debtDao().find(debt)!!.remainingCachedMinor)
            val originalDue = checks.find(id)!!.originalDueDate
            val k = key(); val version = checks.find(id)!!.version
            ops.changeCheckStatus(k, id, version, event, if (event == CheckEvent.POSTPONE) today.plusDays(3) else null).ok()
            assertTrue(ops.changeCheckStatus(k, id, version, event).ok().replayed)
            assertTrue(db.movementDao().find(m.id)!!.reversed)
            assertNull(checks.liveSettlement(id)); assertEquals(100000L, db.debtDao().find(debt)!!.remainingCachedMinor)
            assertEquals("ACTIVE", db.debtDao().find(debt)!!.statusCached)
            assertEquals(originalDue, checks.find(id)!!.originalDueDate)
            assertEquals(if (event == CheckEvent.POSTPONE) 1 else 0, checks.find(id)!!.dueRevision)
        }
    }

    @Test fun legacyMissingClassificationAndNonIntegerAmountsNeedExplicitRepair(): Unit = runBlocking {
        for (assignment in listOf("classification=NULL", "amount_minor=NULL", "amount_minor=60000.5", "due_date='broken'")) {
            val id = active(); nextDay(); breakLegacy(id, assignment)
            ops.reconcileDueChecks()
            val row = checks.find(id)!!
            assertEquals(if (assignment == "classification=NULL") "NEEDS_CLASSIFICATION" else "NEEDS_REPAIR", row.processingState)
            assertNull(checks.liveSettlement(id))
            ops.repairCheck(key(), id, row.version, fields(today)).ok()
            assertEquals("PAID", checks.find(id)!!.status); assertEquals("NONE", checks.find(id)!!.processingState)
            assertEquals("integer", checks.amountStorageType(id))
        }
    }

    @Test fun aConfirmedCheckWithoutANumberCanAutoPayOnItsDueDate(): Unit = runBlocking {
        val id = active(fields(today.plusDays(1)).copy(number = null))
        nextDay(); ops.reconcileDueChecks()
        assertEquals("PAID", checks.find(id)!!.status)
        assertNull(checks.find(id)!!.checkNumber)
        assertNotNull(checks.liveSettlement(id))
    }

    @Test fun archivedCategoryBlocksDuePaymentAndPaidHistoryRemainsConfirmable(): Unit = runBlocking {
        val paid = active(fields(today, CheckPurpose.EXPENSE))
        val future = active(fields(purpose = CheckPurpose.EXPENSE))
        db.categoryDao().archive("sys.expense.food", clock.now().toEpochMilli())
        ops.confirmAssumedPayment(key(), paid, checks.find(paid)!!.version).ok()
        assertEquals("USER_CONFIRMED", payment(paid).provenance)
        nextDay(); ops.reconcileDueChecks()
        val row = checks.find(future)!!
        assertEquals("NEEDS_CLASSIFICATION", row.processingState); assertNull(checks.liveSettlement(future))
        ops.repairCheck(key(), future, row.version, fields(today, CheckPurpose.EXPENSE).copy(categoryId = "sys.expense.other")).ok()
        assertEquals("PAID", checks.find(future)!!.status)
    }

    @Test fun daysClosedAndTimezoneChangesUseDueDatesWithoutRepeatingPayment(): Unit = runBlocking {
        val ids = (1L..3L).map { active(fields(today.plusDays(it))) }
        instant = instant.plusSeconds(5 * 86400)
        assertEquals(3, ops.reconcileDueChecks().paidCheckIds.size)
        assertEquals(listOf("2026-10-15", "2026-10-16", "2026-10-17"), ids.map { payment(it).effectiveDate })
        assertTrue(ops.reconcileDueChecks().paidCheckIds.isEmpty())
        val id = active(); instant = Instant.parse("2026-10-19T11:30:00Z")
        zone = ZoneId.of("UTC"); assertNull(checks.liveSettlement(id))
        zone = ZoneId.of("Pacific/Kiritimati"); ops.reconcileDueChecks()
        assertEquals("PAID", checks.find(id)!!.status); assertEquals(zone.id, checks.find(id)!!.processedZone)
        zone = ZoneId.of("America/New_York"); assertTrue(ops.reconcileDueChecks().paidCheckIds.isEmpty())
    }

    @Test fun autoPaymentAndConfirmationRollBackAtEveryWrite(): Unit = runBlocking {
        for (point in listOf("movement", "check-auto-settlement", "check-auto-paid", "operation-log")) {
            val id = active(); nextDay(); val before = checks.find(id)!!
            faultAt = point; faultHits = 0
            try { ops.reconcileDueChecks(); fail("expected $point") } catch (_: InjectedCrash) { } finally { faultAt = null }
            assertEquals(before, checks.find(id)); assertNull(checks.liveSettlement(id)); assertNull(db.operationLogDao().find(checkAutoPayKey(id, before.dueRevision)))
            ops.reconcileDueChecks(); assertNotNull(checks.liveSettlement(id))
        }
        val id = active(); nextDay(); ops.reconcileDueChecks()
        for (point in listOf("check-provenance-confirmed", "check-provenance-history", "check-confirmed", "operation-log")) {
            val before = checks.find(id)!!; val k = key(); faultAt = point; faultHits = 0
            try { ops.confirmAssumedPayment(k, id, before.version); fail("expected $point") } catch (_: InjectedCrash) { } finally { faultAt = null }
            assertEquals(before, checks.find(id)); assertEquals("AUTO_ASSUMED", payment(id).provenance); assertNull(db.operationLogDao().find(k))
        }
        ops.confirmAssumedPayment(key(), id, checks.find(id)!!.version).ok()
    }

    @Test fun repairAndAppliedPaymentReversalRollBackIncludingNestedOperationLogs(): Unit = runBlocking {
        val id = active(); nextDay(); breakLegacy(id, "classification=NULL"); ops.reconcileDueChecks()
        for ((point, occurrence) in listOf("check-repaired" to 1, "check-repair-audit" to 1, "movement" to 1, "check-auto-settlement" to 1,
            "check-auto-paid" to 1, "operation-log" to 1, "operation-log" to 2)) {
            val before = checks.find(id)!!; val k = key(); faultAt = point; faultNumber = occurrence; faultHits = 0
            try { ops.repairCheck(k, id, before.version, fields(today)); fail("expected $point/$occurrence") }
            catch (_: InjectedCrash) { } finally { faultAt = null; faultNumber = 1 }
            assertEquals(before, checks.find(id)); assertNull(checks.liveSettlement(id)); assertNull(db.operationLogDao().find(k))
            assertNull(db.operationLogDao().find(checkAutoPayKey(id, before.dueRevision)))
        }
        ops.repairCheck(key(), id, checks.find(id)!!.version, fields(today)).ok()
        val debt = ops.createDebt(key(), NewDebt(OriginationType.CREDIT_PURCHASE, "test", money(), today, categoryId = "sys.expense.food")).ok().value
        ops.applyMovementToDebt(key(), debt, 1, payment(id).id, money(), confirmReclassification = true).ok()
        for (point in listOf("check-due-change", "check-reversal", "check-settlement-reversed", "debt-settlement-reversed", "debt-refresh", "check-status", "operation-log")) {
            val before = checks.find(id)!!; val debtBefore = db.debtDao().find(debt); val k = key(); faultAt = point; faultHits = 0
            try { ops.changeCheckStatus(k, id, before.version, CheckEvent.POSTPONE, today.plusDays(3)); fail("expected $point") }
            catch (_: InjectedCrash) { } finally { faultAt = null }
            assertEquals(before, checks.find(id)); assertEquals(debtBefore, db.debtDao().find(debt))
            assertFalse(payment(id).reversed); assertNull(db.operationLogDao().find(k))
        }
        ops.changeCheckStatus(key(), id, checks.find(id)!!.version, CheckEvent.RETURN).ok()
    }
    @Test fun noticeClaimsAreOncePerRevisionAndConfirmedAlertsAreWithdrawn(): Unit = runBlocking {
        val id = active(); nextDay()
        val posts = java.util.concurrent.CopyOnWriteArrayList<String>()
        val cancelled = java.util.concurrent.CopyOnWriteArrayList<String>()
        val poster = object : app.daftar.data.schedule.AssumedPaymentPoster {
            override fun post(check: CheckEntity) { posts += "${check.id}:${check.dueRevision}" }
            override fun cancel(checkId: String, revision: Int) { cancelled += "$checkId:$revision" }
        }
        coroutineScope { List(2) { async(Dispatchers.Default) { app.daftar.data.schedule.DueCheckEngine(db, clock, poster).run() } }.awaitAll() }
        assertEquals(listOf("$id:0"), posts.toList())
        assertEquals(1, db.checkAutoPayNoticeDao().all().size)
        ops.changeCheckStatus(key(), id, checks.find(id)!!.version, CheckEvent.POSTPONE, today.plusDays(1)).ok()
        app.daftar.data.schedule.DueCheckEngine(db, clock, poster).run()
        assertTrue(cancelled.contains("$id:0"))
        nextDay(); app.daftar.data.schedule.DueCheckEngine(db, clock, poster).run()
        assertEquals(listOf("$id:0", "$id:1"), posts.toList())
        ops.confirmAssumedPayment(key(), id, checks.find(id)!!.version).ok()
        app.daftar.data.schedule.DueCheckEngine(db, clock, poster).run()
        assertTrue(cancelled.contains("$id:1")); assertEquals(2, posts.size)
    }

    @Test fun schemaOneUpgradesWithoutLosingFinancialRecords(): Unit = runBlocking {
        val id = active(fields(today)); val movement = payment(id)
        // Reconstruct the previous schema from v2 by removing only the newly added table.
        val sql = db.openHelper.writableDatabase
        sql.execSQL("DROP TABLE check_auto_pay_notice")
        sql.execSQL("PRAGMA user_version=1")
        db.close()
        db = (DatabaseOpener(context, DbKeyProvider(keystore, keyFile, context.getDatabasePath(AppDatabase.FILE_NAME))).open() as DatabaseState.Ready).database
        assertEquals("PAID", db.checkDao().find(id)!!.status)
        assertEquals(movement, db.movementDao().find(movement.id))
        assertTrue(db.checkAutoPayNoticeDao().all().isEmpty())
        assertEquals(2, db.openHelper.writableDatabase.version)
    }

}
