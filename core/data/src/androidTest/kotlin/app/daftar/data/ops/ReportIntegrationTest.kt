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
class ReportIntegrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val keystore = KeystoreWrapper()
    private val keyFile get() = File(context.noBackupFilesDir, "test-reports/db.wrapped")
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
    private fun period()=Period.month(YearMonth.from(today))
    private suspend fun movement(type:Classification,n:Long,currency:Currency=Currency.JOD,date:LocalDate=today):String =
        ops.recordMovement(key(),NewMovement(type.direction,type,when(type){Classification.INCOME->"sys.income.salary";Classification.EXPENSE->"sys.expense.food";else->null},Money(n,currency),date)).ok().value
    @Test fun reportsMatchLedgerAndRefreshAfterAssumedReclassificationWithoutAnotherMovement():Unit=runBlocking {
        ops.enableCurrency(Currency.USD,false)
        ops.setOpeningBalance(key(),money(500000),today).ok()
        movement(Classification.INCOME,100000);movement(Classification.PRINCIPAL_IN,20000)
        movement(Classification.EXPENSE,30000);movement(Classification.PRINCIPAL_OUT,10000)
        movement(Classification.INCOME,900000,Currency.USD)
        movement(Classification.EXPENSE,999000,date=today.minusMonths(1))
        val reversed=movement(Classification.EXPENSE,123000)
        ops.reverseMovement(key(),reversed,db.movementDao().find(reversed)!!.version).ok()
        val check=ops.createCheckDraft(key()).ok().value
        val purpose=CheckPurpose.OTHER_PAYMENT
        ops.activateCheck(key(),check,1,CheckFields("R01",money(40000),today.plusDays(1),purpose,purpose.classification)).ok()
        instant=instant.plusSeconds(86400);ops.reconcileDueChecks()
        val report=app.daftar.data.repository.ReportRepository(db, clock)
        val s=report.snapshot(period(),Currency.JOD).summary
        assertEquals(repo.totals(period()).getValue(Currency.JOD),s.totals)
        assertEquals(120000L,s.totals.totalIn.minor);assertEquals(80000L,s.totals.totalOut.minor);assertEquals(40000L,s.totals.netChange.minor)
        assertEquals(40000L,s.assumedOut.minor);assertEquals(1,s.assumedCount);assertEquals(1,s.reviewCount)
        val before=db.movementDao().count()
        val m=db.movementDao().find(checks.liveSettlement(check)!!.movementId)!!
        ops.reclassifyMovement(key(),m.id,m.version,Classification.EXPENSE,"sys.expense.food").ok()
        val updated=report.observe(period(),Currency.JOD).first {it.summary.reviewCount==0}.summary
        assertEquals(70000L,updated.totals.expense.minor);assertEquals(80000L,updated.totals.totalOut.minor)
        assertEquals(40000L,updated.assumedOut.minor);assertEquals(before,db.movementDao().count())
        ops.confirmAssumedPayment(key(),check,checks.find(check)!!.version).ok()
        assertEquals(0L,report.snapshot(period(),Currency.JOD).summary.assumedOut.minor)
        assertEquals(900000L,report.snapshot(period(),Currency.USD).summary.totals.income.minor)
    }
    @Test fun futureCoverageAcrossMonthsAndSharedPaidMovementRemainConsistent():Unit=runBlocking {
        val debt=ops.createDebt(key(),NewDebt(OriginationType.CREDIT_PURCHASE,"person",money(100000),today,dueDate=LocalDate.of(2026,11,2),categoryId="sys.expense.food")).ok().value
        val check=ops.createCheckDraft(key()).ok().value
        val purpose=CheckPurpose.OTHER_PAYMENT
        ops.activateCheck(key(),check,1,CheckFields("R02",money(),LocalDate.of(2026,10,31),purpose,purpose.classification)).ok()
        ops.linkDebtCheck(key(),debt,check,CheckLinkType.COVERS,money()).ok()
        val p=Period(LocalDate.of(2026,10,1),LocalDate.of(2026,11,30));val report=app.daftar.data.repository.ReportRepository(db, clock)
        val before=db.movementDao().count()
        val first=report.snapshot(p,Currency.JOD)
        val groups=ReportGrouping.upcoming(first.schedule.expected,first.schedule.coverage,Currency.JOD,p,ReportBucket.MONTH)
        assertEquals(listOf(60000L,40000L),groups.map {it.forecast.minor})
        assertEquals(before,db.movementDao().count())
        ops.payCheckManually(key(),check,checks.find(check)!!.version,today).ok()
        val m=checks.liveSettlement(check)!!.movementId
        ops.applyMovementToDebt(key(),debt,db.debtDao().find(debt)!!.version,m,money(),confirmReclassification=true).ok()
        val paid=report.snapshot(p,Currency.JOD)
        assertEquals(60000L,paid.summary.totals.totalOut.minor)
        assertEquals(1,paid.schedule.movements.count {!it.reversed})
        assertEquals(40000L,ReportGrouping.upcoming(paid.schedule.expected,paid.schedule.coverage,Currency.JOD,p,ReportBucket.MONTH).single().forecast.minor)
    }
    @Test fun currentDebtCohortSeparatesDirectionsAndUpdatesPartialAmounts():Unit=runBlocking {
        val a=ops.createDebt(key(),NewDebt(OriginationType.CASH_BORROWED,"same",money(100000),today,dueDate=today.plusDays(3))).ok().value
        ops.createDebt(key(),NewDebt(OriginationType.CASH_LENT,"same",money(40000),today)).ok()
        ops.createDebt(key(),NewDebt(OriginationType.CASH_BORROWED,"prior",money(9000),today.minusMonths(1))).ok()
        ops.settleDebt(key(),a,db.debtDao().find(a)!!.version,money(30000),today).ok()
        val repo=app.daftar.data.repository.ReportRepository(db, clock)
        val snapshot=repo.snapshot(period(),Currency.JOD)
        val rows=ReportGrouping.debts(snapshot.debts,Currency.JOD,period())
        assertEquals(2,rows.size)
        assertEquals(70000L,rows.first {it.direction==app.daftar.domain.debt.DebtDirection.PAYABLE}.remaining.minor)
        assertEquals(40000L,rows.first {it.direction==app.daftar.domain.debt.DebtDirection.RECEIVABLE}.remaining.minor)
        assertEquals(today.plusDays(3),rows.first {it.direction==app.daftar.domain.debt.DebtDirection.PAYABLE}.earliestDue)
        ops.settleDebt(key(),a,db.debtDao().find(a)!!.version,money(70000),today).ok()
        val after=repo.snapshot(period(),Currency.JOD)
        assertEquals(1,ReportGrouping.debts(after.debts,Currency.JOD,period()).size)
    }
}
