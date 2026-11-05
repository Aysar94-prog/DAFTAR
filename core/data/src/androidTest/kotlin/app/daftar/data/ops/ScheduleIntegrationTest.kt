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
import kotlinx.coroutines.flow.first
import app.daftar.data.repository.TimelineRepository
import app.daftar.domain.metrics.*
import app.daftar.data.schedule.*
import app.daftar.domain.movement.Provenance
import app.daftar.domain.reminder.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScheduleIntegrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keystore = KeystoreWrapper()
    private val keyFile get() = File(context.noBackupFilesDir, "test-schedule/db.wrapped")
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

    @Test fun linkedCoverageAndJointSettlementNeverDuplicateMoneyOrMutateBalances(): Unit = runBlocking {
        val debt=ops.createDebt(key(),NewDebt(OriginationType.CREDIT_PURCHASE,"person",money(100000),today,dueDate=today.plusDays(1),categoryId="sys.expense.food")).ok().value
        val check=active()
        val balance=repo.recordedBalances(today)
        ops.linkDebtCheck(key(),debt,check,CheckLinkType.COVERS,money()).ok()
        val source=TimelineRepository(db)
        val before=source.observeSchedule().first()
        assertEquals(2,before.expected.size)
        assertEquals(100000L,ExpectedTotals.sum(before.expected,before.coverage).single().minor)
        assertEquals(balance,repo.recordedBalances(today))
        nextDay(); ops.reconcileDueChecks()
        val paid=source.observeTimeline { today }.first()
        assertEquals(1,paid.events.filterIsInstance<TimelineEvent.Actual>().size)
        assertFalse(paid.events.filterIsInstance<TimelineEvent.Expected>().any { it.item.kind==ExpectedKind.CHECK })
        assertEquals(100000L,db.debtDao().find(debt)!!.remainingCachedMinor)
        val m=payment(check)
        ops.applyMovementToDebt(key(),debt,db.debtDao().find(debt)!!.version,m.id,money(),confirmReclassification=true).ok()
        val applied=source.observeTimeline { today }.first()
        val actual=applied.events.filterIsInstance<TimelineEvent.Actual>().single()
        assertEquals(setOf(SourceBadge.CHECK,SourceBadge.DEBT),actual.badges)
        assertEquals(m.id,actual.movement.id); assertTrue(actual.assumed)
        assertEquals(40000L,applied.events.filterIsInstance<TimelineEvent.Expected>().single().item.amount.minor)
        ops.changeCheckStatus(key(),check,checks.find(check)!!.version,CheckEvent.RETURN).ok()
        val reversed=source.observeTimeline { today }.first()
        assertTrue(reversed.events.none { it is TimelineEvent.Actual })
        assertEquals(100000L,reversed.events.filterIsInstance<TimelineEvent.Expected>().single().item.amount.minor)
    }

    @Test fun contextIsNotCoverageAndUndatedCorruptChecksRemainVisibleWithoutGuessing(): Unit = runBlocking {
        val debt=ops.createDebt(key(),NewDebt(OriginationType.CREDIT_PURCHASE,"person",money(100000),today,dueDate=today.plusDays(1),categoryId="sys.expense.food")).ok().value
        ops.createDebt(key(),NewDebt(OriginationType.CREDIT_SALE,"receivable",money(100000),today,dueDate=today.plusDays(1),categoryId="sys.income.sales")).ok()
        val check=active(); ops.linkDebtCheck(key(),debt,check,CheckLinkType.CONTEXT).ok()
        val source=TimelineRepository(db)
        assertEquals(160000L,source.observeSchedule().first().let { ExpectedTotals.sum(it.expected,it.coverage) }.single().minor)
        breakLegacy(check,"amount_minor=60000.5,due_date=NULL,processing_state='NEEDS_REPAIR'")
        val snapshot=source.observeSchedule().first()
        assertEquals(1,snapshot.expected.size); assertEquals(ExpectedKind.DEBT,snapshot.expected.single().kind)
        assertEquals(check,snapshot.issues.single().id); assertNull(snapshot.issues.single().amount); assertNull(snapshot.issues.single().dueDate)
        assertEquals(check,source.observeTimeline { today }.first().issues.single().id)
    }

    @Test fun checkReminderStopsAfterAssumedPaymentAndDebtPartialPaymentDoesNotRepeatReminder(): Unit = runBlocking {
        val check=ops.createCheckDraft(key()).ok().value
        ops.saveCheckDraft(key(),check,1,fields(),1).ok()
        ops.activateCheck(key(),check,checks.find(check)!!.version,fields()).ok()
        val debt=ops.createDebt(key(),NewDebt(OriginationType.CREDIT_PURCHASE,"person",money(100000),today,dueDate=today.plusDays(1),categoryId="sys.expense.food",reminderOffsets=1)).ok().value
        val posted=mutableListOf<DueReminder>(); val cancelled=mutableListOf<Int>()
        val poster=object:ReminderPoster {
            override fun post(reminder:DueReminder) { posted+=reminder }
            override fun postSummary(reminders:List<DueReminder>) { posted+=reminders }
            override fun cancel(notificationId:Int) { cancelled+=notificationId }
        }
        val engine=ReminderEngine(db,clock,listOf(CheckReminderSource(db,clock),DebtReminderSource(db,clock)),poster)
        engine.run(); assertEquals(setOf(ReminderTargetType.CHECK,ReminderTargetType.DEBT),posted.map { it.key.type }.toSet())
        ops.settleDebt(key(),debt,db.debtDao().find(debt)!!.version,money(50000),today).ok()
        engine.run(); assertEquals(2,posted.size)
        assertFalse(cancelled.contains(ReminderPlanner.notificationId(ReminderKey(ReminderTargetType.DEBT,debt,0,1))))
        assertEquals(50000L,DebtReminderSource(db,clock).activeTargets().single().amount.minor)
        nextDay(); ops.reconcileDueChecks(); engine.run()
        assertTrue(cancelled.contains(ReminderPlanner.notificationId(ReminderKey(ReminderTargetType.CHECK,check,0,1))))
        ops.settleDebt(key(),debt,db.debtDao().find(debt)!!.version,money(50000),today).ok(); engine.run()
        assertTrue(cancelled.contains(ReminderPlanner.notificationId(ReminderKey(ReminderTargetType.DEBT,debt,0,1))))
        assertEquals(2,posted.size)
    }
    @Test fun oldDraftAndChangedDateRepairStartRemindersAtTheirActualRevision(): Unit = runBlocking {
        val created = today
        val due = today.plusDays(8)
        val mask = ReminderPlanner.maskOf(setOf(1,7))
        suspend fun draft(): String {
            val id=ops.createCheckDraft(key()).ok().value
            ops.saveCheckDraft(key(),id,1,fields(due),mask).ok()
            return id
        }
        val late = draft(); val repaired = draft(); val sameDate = draft()
        for (id in listOf(repaired,sameDate)) ops.activateCheck(key(),id,checks.find(id)!!.version,fields(due)).ok()
        instant=instant.plusSeconds(7*86400)
        ops.activateCheck(key(),late,checks.find(late)!!.version,fields(due)).ok()
        breakLegacy(repaired,"due_date=NULL,processing_state='NEEDS_REPAIR'")
        ops.repairCheck(key(),repaired,checks.find(repaired)!!.version,fields(due)).ok()
        breakLegacy(sameDate,"classification=NULL,processing_state='NEEDS_CLASSIFICATION'")
        ops.repairCheck(key(),sameDate,checks.find(sameDate)!!.version,fields(due)).ok()
        val targets=CheckReminderSource(db,clock).activeTargets().associateBy { it.id }
        for (id in listOf(late,repaired)) {
            assertEquals(today,targets.getValue(id).scheduledOn)
            assertEquals(listOf(1),ReminderPlanner.candidates(targets.getValue(id)).map { it.key.offsetDays })
        }
        assertEquals(created,targets.getValue(sameDate).scheduledOn)
        assertEquals(listOf(1,7),ReminderPlanner.candidates(targets.getValue(sameDate)).map { it.key.offsetDays })
    }

}
