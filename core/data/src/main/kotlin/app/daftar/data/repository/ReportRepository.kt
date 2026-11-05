package app.daftar.data.repository

import androidx.room.withTransaction
import app.daftar.data.db.*
import app.daftar.domain.metrics.*
import app.daftar.domain.money.Currency
import app.daftar.domain.debt.DebtDirection
import java.time.LocalDate
import app.daftar.domain.metrics.MonthlyForecast
import app.daftar.domain.time.AppClock
import kotlinx.coroutines.flow.*

data class ReportSnapshot(val period:Period,val summary:PeriodSummary,val schedule:ScheduleSnapshot,val categories:List<CategoryEntity>,val debts:List<DebtReportItem>,val monthlyForecast:MonthlyForecast?=null)
class ReportRepository(private val db:AppDatabase, private val clock:AppClock) {
    private val ledger=LedgerRepository(db)
    private val timeline=TimelineRepository(db,clock)
    private val forecast=MonthlyForecastRepository(db)
    fun observe(period:Period,currency:Currency):Flow<ReportSnapshot> = combine(
        timeline.observeSchedule().map {Unit},db.categoryDao().observeAll().map {Unit},db.currencyDao().observeAll().map {Unit}
    ){_,_,_->Unit}.map { snapshot(period,currency) }
    suspend fun snapshot(period:Period,currency:Currency):ReportSnapshot = db.withTransaction {
        val debts=db.debtDao().all().filter {it.statusCached in listOf("ACTIVE","PARTIALLY_PAID")}.mapNotNull {d->
            val c=Currency.fromCode(d.currency) ?: return@mapNotNull null
            DebtReportItem(d.id,d.counterpartyName,DebtDirection.valueOf(d.direction),app.daftar.domain.money.Money(d.remainingCachedMinor,c),LocalDate.parse(d.debtDate),d.dueDate?.let(LocalDate::parse))
        }
        val schedule=timeline.snapshot(forecastPeriod=period)
        val actual = schedule.movements.filter { !it.effectiveDate.isAfter(clock.today()) }
        val totals = if(period.start.isAfter(clock.today())) FlowMetrics.totals(emptyList(),currency,period)
            else ledger.totals(Period(period.start,minOf(period.endInclusive,clock.today())))[currency] ?: FlowMetrics.totals(emptyList(),currency,period)
        ReportSnapshot(period,ComputePeriodSummary.fromTotals(totals,actual,period),schedule,db.categoryDao().all(),debts,
            forecast.forPeriod(period,clock.today(),currency,schedule.expected,schedule.coverage))
    }
}
