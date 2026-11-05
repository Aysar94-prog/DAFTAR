package app.daftar.domain.metrics

import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.domain.movement.Movement
import app.daftar.domain.movement.Provenance
import app.daftar.domain.debt.DebtDirection
import java.math.BigInteger
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** Display percentages stay integer basis points; money never passes through floating point. */
data class CategoryTotal(val categoryId:String?,val amount:Money) {
    fun basisPoints(total:Money):Int {
        require(total.currency==amount.currency)
        return if(total.minor==0L) 0 else BigInteger.valueOf(amount.minor).multiply(BigInteger.valueOf(10_000)).divide(BigInteger.valueOf(total.minor)).intValueExact()
    }
}
data class PeriodSummary(val totals:FlowTotals,val reviewCount:Int,val assumedOut:Money,val assumedCount:Int,
    val incomeCategories:List<CategoryTotal>,val expenseCategories:List<CategoryTotal>)

/** FlowMetrics and the SQL-backed ledger supply the same FlowTotals, including INV-08. */
object ComputePeriodSummary {
    operator fun invoke(movements:List<Movement>,currency:Currency,period:Period):PeriodSummary {
        val unique=movements.distinctBy {it.id}
        return fromTotals(FlowMetrics.totals(unique,currency,period),unique,period)
    }
    fun fromTotals(totals:FlowTotals,movements:List<Movement>,period:Period):PeriodSummary {
        val rows=movements.distinctBy {it.id}.filter {!it.reversed && it.amount.currency==totals.currency && it.effectiveDate in period}
        val assumed=rows.filter {it.direction==Direction.OUT && it.provenance==Provenance.AUTO_ASSUMED}
        fun categories(type:Classification)=rows.filter {it.classification==type}.groupBy {it.category?.id}.map {(id,ms)->
            CategoryTotal(id,Money(ms.fold(0L){sum,m->Math.addExact(sum,m.amount.minor)},totals.currency))
        }.sortedWith(compareByDescending<CategoryTotal>{it.amount.minor}.thenBy {it.categoryId.orEmpty()})
        return PeriodSummary(totals,rows.count {it.classification==Classification.OTHER_OUTFLOW},
            Money(assumed.fold(0L){sum,m->Math.addExact(sum,m.amount.minor)},totals.currency),assumed.size,categories(Classification.INCOME),categories(Classification.EXPENSE))
    }
}
enum class ReportBucket { WEEK, MONTH }
data class DueReportGroup(val start:LocalDate,val originalByKind:Map<ExpectedKind,Money>,val forecast:Money,val items:List<ExpectedItem>)
data class DebtReportItem(val id:String,val person:String,val direction:DebtDirection,val remaining:Money,val originated:LocalDate,val due:LocalDate?)
data class PersonDebtTotal(val person:String,val direction:DebtDirection,val remaining:Money,val earliestDue:LocalDate?,val debts:List<DebtReportItem>)
object ReportGrouping {
    /** Saturday matches the app calendar. Coverage is allocated before bucketing, not per bucket. */
    fun upcoming(items:List<ExpectedItem>,coverage:List<ExpectedCoverage>,currency:Currency,period:Period,bucket:ReportBucket):List<DueReportGroup> {
        val selected=items.filter {!it.settled && it.amount.currency==currency && it.dueDate in period}.distinctBy {it.kind to it.id}
        val amounts=ExpectedTotals.forecastAmounts(selected,coverage)
        return selected.groupBy {if(bucket==ReportBucket.MONTH)it.dueDate.withDayOfMonth(1) else it.dueDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY))}
            .toSortedMap().map {(date,rows)->
                val original=rows.groupBy {it.kind}.mapValues {(_,ms)->Money(ms.fold(0L){sum,m->Math.addExact(sum,m.amount.minor)},currency)}
                DueReportGroup(date,original,Money(rows.fold(0L){sum,m->Math.addExact(sum,amounts.getValue(m.kind to m.id).minor)},currency),rows)
            }
    }
    /** Current remaining amounts for debts originated in the selected period; never a historical balance. */
    fun debts(items:List<DebtReportItem>,currency:Currency,period:Period):List<PersonDebtTotal> =
        items.distinctBy {it.id}.filter {it.remaining.currency==currency && it.remaining.minor>0 && it.originated in period}
            .groupBy {it.person.trim() to it.direction}.map {(key,rows)->
                PersonDebtTotal(key.first,key.second,Money(rows.fold(0L){sum,d->Math.addExact(sum,d.remaining.minor)},currency),rows.mapNotNull {it.due}.minOrNull(),rows)
            }.sortedWith(compareBy<PersonDebtTotal>{it.direction.name}.thenBy {it.person})
}
