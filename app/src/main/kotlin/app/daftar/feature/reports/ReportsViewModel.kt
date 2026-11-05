package app.daftar.feature.reports

import androidx.lifecycle.*
import app.daftar.domain.metrics.*
import app.daftar.domain.money.Currency
import app.daftar.data.repository.ReportSnapshot
import app.daftar.root.LedgerGraph
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

enum class ReportKind { SUMMARY, INCOME, EXPENSE, CATEGORIES, UPCOMING, DEBTS }
data class ReportSelection(val period:Period,val currency:Currency)
data class ReportLoad(val snapshot:ReportSnapshot?=null,val error:Boolean=false)
@HiltViewModel
class ReportsViewModel @Inject constructor(val graph:LedgerGraph,private val saved:SavedStateHandle):ViewModel() {
    private val initial=Period.month(YearMonth.from(graph.clock.today()))
    private val range=saved.getStateFlow("report_range","${initial.start}|${initial.endInclusive}")
    val currency=saved.getStateFlow("report_currency",Currency.JOD.code)
    val section=saved.getStateFlow<String?>("report_section",null)
    val grouping=saved.getStateFlow("report_group",ReportBucket.WEEK.name)
    val categoryIncome=saved.getStateFlow("category_income",false)
    val includeFutureInMonth=saved.getStateFlow("report_include_future_month",false)
    val dateError=MutableStateFlow(false)
    val currencies=graph.db.currencyDao().observeAll().stateIn(viewModelScope,SharingStarted.Eagerly,emptyList())
    val selection=combine(range,currency){r,c->val parts=r.split('|');ReportSelection(Period(LocalDate.parse(parts[0]),LocalDate.parse(parts[1])),requireNotNull(Currency.fromCode(c)))}
        .stateIn(viewModelScope,SharingStarted.Eagerly,ReportSelection(initial,Currency.JOD))
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val state=selection.flatMapLatest {selection-> graph.reports.observe(selection.period,selection.currency).map {ReportLoad(it)}.catch {emit(ReportLoad(error=true))} }
        .stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),ReportLoad())
    init {viewModelScope.launch {currencies.collect {list->
        if(list.isNotEmpty() && list.none {it.code==currency.value}) saved["report_currency"]=(list.find {it.isDefault} ?: list.first()).code
        else if(!saved.contains("currency_chosen") && list.isNotEmpty()) {saved["report_currency"]=(list.find {it.isDefault} ?: list.first()).code;saved["currency_chosen"]=true}
    }}}
    fun chooseCurrency(code:String){saved["report_currency"]=code;saved["currency_chosen"]=true}
    fun open(kind:ReportKind?){saved["report_section"]=kind?.name}
    fun group(value:ReportBucket){saved["report_group"]=value.name}
    fun income(value:Boolean){saved["category_income"]=value}
    fun includeFuture(value:Boolean){saved["report_include_future_month"]=value}
    fun period(from:String,until:String){
        val p=runCatching {Period(LocalDate.parse(from),LocalDate.parse(until))}.getOrNull()
        dateError.value=p==null
        if(p!=null){saved["report_range"]="${p.start}|${p.endInclusive}"}
    }
    fun month(delta:Long){val p=Period.month(YearMonth.from(selection.value.period.start).plusMonths(delta));period(p.start.toString(),p.endInclusive.toString())}
}
