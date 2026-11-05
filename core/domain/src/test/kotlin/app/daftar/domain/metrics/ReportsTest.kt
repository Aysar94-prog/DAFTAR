package app.daftar.domain.metrics

import app.daftar.domain.movement
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.*
import app.daftar.domain.debt.DebtDirection
import java.time.LocalDate
import java.time.YearMonth
import kotlin.random.Random
import org.junit.Test
import org.junit.Assert.*

class ReportsTest {
    private val jod=Currency.JOD
    private val period=Period.month(YearMonth.of(2026,10))
    private fun money(n:Long)=Money(n,jod)
    @Test fun summarySharesTotalsAndSeparatesPrincipalReviewAndAssumedPayments() {
        val rows=listOf(movement(Classification.INCOME,100),movement(Classification.PRINCIPAL_IN,50),
            movement(Classification.EXPENSE,25,provenance=Provenance.AUTO_ASSUMED),
            movement(Classification.PRINCIPAL_OUT,30,provenance=Provenance.AUTO_ASSUMED),
            movement(Classification.OTHER_OUTFLOW,40,provenance=Provenance.AUTO_ASSUMED),
            movement(Classification.EXPENSE,99,reversed=true),movement(Classification.INCOME,999,currency=Currency.USD),
            movement(Classification.INCOME,999,date=LocalDate.of(2026,9,30)))
        val s=ComputePeriodSummary(rows+rows.first(),jod,period)
        assertEquals(FlowMetrics.totals(rows,jod,period),s.totals)
        assertEquals(150L,s.totals.totalIn.minor);assertEquals(95L,s.totals.totalOut.minor);assertEquals(55L,s.totals.netChange.minor)
        assertEquals(1,s.reviewCount);assertEquals(money(95),s.assumedOut);assertEquals(3,s.assumedCount)
        assertEquals(money(100),s.incomeCategories.single().amount);assertEquals(money(25),s.expenseCategories.single().amount)
    }
    @Test fun categorySharesUseIntegerArithmeticEvenAtLongLimit() {
        val a=movement(Classification.INCOME,Long.MAX_VALUE-1)
        val b=movement(Classification.INCOME,1,category=CategoryRef("second",CategoryKind.INCOME))
        val s=ComputePeriodSummary(listOf(a,b),jod,period)
        assertEquals(Long.MAX_VALUE,s.totals.income.minor)
        assertEquals(9999,s.incomeCategories.first().basisPoints(s.totals.income))
        assertEquals(0,s.incomeCategories.last().basisPoints(s.totals.income))
        assertEquals(0,CategoryTotal(null,money(0)).basisPoints(money(0)))
        assertThrows(IllegalArgumentException::class.java){CategoryTotal(null,money(1)).basisPoints(Money(1,Currency.USD))}
        assertThrows(ArithmeticException::class.java){ComputePeriodSummary(listOf(a,movement(Classification.INCOME,2)),jod,period)}
    }
    @Test fun emptyAndEffectiveDateBoundariesExcludeCreationTimeAndForeignCurrencies() {
        val empty=ComputePeriodSummary(emptyList(),jod,period)
        assertEquals(money(0),empty.totals.netChange);assertEquals(0,empty.reviewCount);assertEquals(0,empty.assumedCount)
        assertTrue(empty.expenseCategories.isEmpty())
        val rows=listOf(movement(Classification.EXPENSE,10,date=period.start),movement(Classification.EXPENSE,20,date=period.endInclusive),
            movement(Classification.EXPENSE,40,date=period.endInclusive.plusDays(1)),movement(Classification.EXPENSE,80,date=period.start.minusDays(1)))
        assertEquals(money(30),ComputePeriodSummary(rows,jod,period).totals.expense)
        assertEquals(Money(0,Currency.USD),ComputePeriodSummary(rows,Currency.USD,period).totals.expense)
    }
    private fun due(kind:ExpectedKind,id:String,n:Long,date:LocalDate)=ExpectedItem(kind,id,id,money(n),date)
    @Test fun explicitCoverageAcrossMonthsIsDeductedOnceBeforeGrouping() {
        val check=due(ExpectedKind.CHECK,"c",60,LocalDate.of(2026,10,31))
        val debt=due(ExpectedKind.DEBT,"d",100,LocalDate.of(2026,11,2))
        val coverage=listOf(ExpectedCoverage("c","d",money(60)))
        val all=Period(period.start,LocalDate.of(2026,11,30))
        val groups=ReportGrouping.upcoming(listOf(check,debt,check),coverage,jod,all,ReportBucket.MONTH)
        assertEquals(listOf(60L,40L),groups.map {it.forecast.minor})
        assertEquals(money(100),groups.last().originalByKind[ExpectedKind.DEBT])
        assertEquals(money(100),ExpectedTotals.sum(listOf(check,debt),coverage).single())
        assertEquals(60L,ReportGrouping.upcoming(listOf(check,debt),coverage,jod,period,ReportBucket.MONTH).single().forecast.minor)
        assertEquals(LocalDate.of(2026,10,31),ReportGrouping.upcoming(listOf(check,debt),coverage,jod,all,ReportBucket.WEEK).single().start)
        assertEquals(100L,debt.amount.minor)
    }
    @Test fun dueTypesCurrenciesAndLiveSettlementAreRespected() {
        val day=period.start
        val bill=due(ExpectedKind.BILL,"b",15,day)
        val installment=due(ExpectedKind.INSTALLMENT,"i",25,day.plusDays(8))
        val settled=due(ExpectedKind.CHECK,"c",50,day).copy(settled=true)
        val foreign=due(ExpectedKind.DEBT,"d",99,day).copy(amount=Money(99,Currency.USD))
        val out=due(ExpectedKind.BILL,"outside",100,period.endInclusive.plusDays(1))
        val groups=ReportGrouping.upcoming(listOf(bill,installment,settled,foreign,out),emptyList(),jod,period,ReportBucket.WEEK)
        assertEquals(40L,groups.sumOf {it.forecast.minor});assertEquals(2,groups.size)
        assertEquals(setOf(ExpectedKind.BILL,ExpectedKind.INSTALLMENT),groups.flatMap {it.originalByKind.keys}.toSet())
        assertTrue(ReportGrouping.upcoming(emptyList(),emptyList(),jod,period,ReportBucket.MONTH).isEmpty())
    }
    @Test fun debtsGroupByPersonAndDirectionWithoutNettingOrHistoricalClaims() {
        fun debt(id:String,name:String,dir:DebtDirection,n:Long,date:LocalDate=period.start,due:LocalDate?=null)=DebtReportItem(id,name,dir,money(n),date,due)
        val a=debt("a"," person ",DebtDirection.PAYABLE,50,due=period.start.plusDays(4))
        val b=debt("b","person",DebtDirection.PAYABLE,30,due=period.start.plusDays(2))
        val c=debt("c","person",DebtDirection.RECEIVABLE,40)
        val d=debt("d","other",DebtDirection.PAYABLE,10)
        val rows=ReportGrouping.debts(listOf(a,b,c,d,a,debt("z","zero",DebtDirection.PAYABLE,0),
            debt("old","old",DebtDirection.PAYABLE,100,period.start.minusDays(1)),d.copy(id="foreign",remaining=Money(300,Currency.USD))),jod,period)
        assertEquals(3,rows.size)
        val payable=rows.first {it.person=="person" && it.direction==DebtDirection.PAYABLE}
        assertEquals(money(80),payable.remaining);assertEquals(period.start.plusDays(2),payable.earliestDue)
        assertEquals(money(40),rows.first {it.direction==DebtDirection.RECEIVABLE}.remaining)
        assertNull(rows.first {it.person=="other"}.earliestDue)
    }
    @Test fun thousandMixedHistoriesMatchInvariantAndCategoryTotals() {
        val random=Random(218)
        repeat(1000) {
            val rows=List(30){movement(Classification.entries.random(random),random.nextLong(1,10000),reversed=random.nextInt(5)==0,
                currency=if(random.nextBoolean())jod else Currency.USD,date=period.start.plusDays(random.nextLong(-5,36)),
                provenance=if(random.nextBoolean())Provenance.AUTO_ASSUMED else Provenance.USER)}
            val s=ComputePeriodSummary(rows,jod,period)
            assertEquals(FlowMetrics.totals(rows,jod,period),s.totals)
            assertEquals(s.totals.totalIn-s.totals.totalOut,s.totals.netChange)
            assertEquals(s.totals.income.minor,s.incomeCategories.sumOf {it.amount.minor})
            assertEquals(s.totals.expense.minor,s.expenseCategories.sumOf {it.amount.minor})
        }
    }
}
