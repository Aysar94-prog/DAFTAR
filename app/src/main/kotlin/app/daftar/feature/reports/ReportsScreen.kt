package app.daftar.feature.reports

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.R
import app.daftar.data.repository.ReportSnapshot
import app.daftar.domain.metrics.*
import app.daftar.domain.debt.DebtDirection
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.ui.categoryName
import app.daftar.ui.formatMoney

private val reportTitles=mapOf(ReportKind.SUMMARY to R.string.rpt_monthly,ReportKind.INCOME to R.string.rpt_income,
    ReportKind.EXPENSE to R.string.rpt_expense,ReportKind.CATEGORIES to R.string.rpt_categories,ReportKind.UPCOMING to R.string.rpt_upcoming,ReportKind.DEBTS to R.string.rpt_debts)
@Composable fun ReportsScreen(vm:ReportsViewModel,onBack:()->Unit,onReview:(Period,String)->Unit,
    onExpected:(ExpectedItem)->Unit,onDebt:(String)->Unit,onRepair:(String)->Unit) {
    val selection by vm.selection.collectAsStateWithLifecycle();val sectionName by vm.section.collectAsStateWithLifecycle()
    val currencies by vm.currencies.collectAsStateWithLifecycle();val load by vm.state.collectAsStateWithLifecycle()
    val dateError by vm.dateError.collectAsStateWithLifecycle();val grouping by vm.grouping.collectAsStateWithLifecycle();val income by vm.categoryIncome.collectAsStateWithLifecycle()
    val includeFuture by vm.includeFutureInMonth.collectAsStateWithLifecycle()
    val section=sectionName?.let(ReportKind::valueOf)
    fun back(){if(section!=null)vm.open(null)else onBack()}
    BackHandler {back()}
    val period=selection.period
    var from by rememberSaveable(period){mutableStateOf(period.start.toString())}
    var until by rememberSaveable(period){mutableStateOf(period.endInclusive.toString())}
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp).testTag("screen_reports"),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        TextButton({back()},modifier=Modifier.testTag("reports_back")){Text(stringResource(R.string.action_back))}
        Text(stringResource(section?.let {reportTitles.getValue(it)} ?: R.string.rpt_title),style=MaterialTheme.typography.titleLarge,modifier=Modifier.semantics {heading()})
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            TextButton({vm.month(-1)},modifier=Modifier.testTag("report_month_previous")){Text(stringResource(R.string.rpt_previous_month))}
            TextButton({vm.month(1)},modifier=Modifier.testTag("report_month_next")){Text(stringResource(R.string.rpt_next_month))}
        }
        Text("${period.start} — ${period.endInclusive}",modifier=Modifier.testTag("report_period"))
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(from,{from=it},label={Text(stringResource(R.string.rpt_from))},singleLine=true,modifier=Modifier.weight(1f).testTag("report_from"))
            OutlinedTextField(until,{until=it},label={Text(stringResource(R.string.rpt_until))},singleLine=true,modifier=Modifier.weight(1f).testTag("report_until"))
        }
        TextButton({vm.period(from,until)},modifier=Modifier.testTag("report_apply_period")){Text(stringResource(R.string.rpt_apply))}
        if(dateError)Text(stringResource(R.string.rpt_period_error),modifier=Modifier.testTag("report_period_error"))
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            currencies.forEach {c->FilterChip(c.code==selection.currency.code,{vm.chooseCurrency(c.code)},label={Text(c.code)},modifier=Modifier.heightIn(min=48.dp).testTag("report_currency_${c.code}"))}
        }
    if(section in setOf(ReportKind.SUMMARY, ReportKind.INCOME, ReportKind.EXPENSE, ReportKind.CATEGORIES)) {
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        FilterChip(!includeFuture,{vm.includeFuture(false)},label={Text(stringResource(R.string.month_view_actual))},modifier=Modifier.testTag("report_period_actual"))
        FilterChip(includeFuture,{vm.includeFuture(true)},label={Text(stringResource(R.string.month_view_forecast))},modifier=Modifier.testTag("report_period_forecast"))
    }
    if(includeFuture) Text(stringResource(R.string.month_view_forecast_note),modifier=Modifier.testTag("report_period_forecast_note"))

    }
        val snapshot=load.snapshot?.takeIf {it.period==period && it.summary.totals.currency==selection.currency}
        if(section==null) {
            ReportKind.entries.forEach {kind->OutlinedButton({vm.open(kind)},modifier=Modifier.fillMaxWidth().testTag("report_open_${kind.name}")){Text(stringResource(reportTitles.getValue(kind)))}}
        } else if(load.error)Text(stringResource(R.string.rpt_error),modifier=Modifier.testTag("report_error"))
        else if(snapshot==null)CircularProgressIndicator(Modifier.testTag("report_loading"))
        else when(section){
            ReportKind.SUMMARY->Summary(snapshot,includeFuture,{onReview(period,selection.currency.code)},onExpected)
            ReportKind.INCOME->CategoryReport(snapshot,true,includeFuture)
            ReportKind.EXPENSE->CategoryReport(snapshot,false,includeFuture)
            ReportKind.CATEGORIES->{
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    FilterChip(income,{vm.income(true)},label={Text(stringResource(R.string.rpt_income))},modifier=Modifier.heightIn(min=48.dp).testTag("report_category_income"))
                    FilterChip(!income,{vm.income(false)},label={Text(stringResource(R.string.rpt_expense))},modifier=Modifier.heightIn(min=48.dp).testTag("report_category_expense"))
                }
                CategoryReport(snapshot,income,includeFuture)
            }
            ReportKind.UPCOMING->{
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {ReportBucket.entries.forEach {bucket->FilterChip(grouping==bucket.name,{vm.group(bucket)},label={Text(stringResource(if(bucket==ReportBucket.WEEK)R.string.rpt_week else R.string.rpt_month))},modifier=Modifier.heightIn(min=48.dp).testTag("report_bucket_${bucket.name}"))}}
                val groups=ReportGrouping.upcoming(snapshot.schedule.expected,snapshot.schedule.coverage,selection.currency,period,ReportBucket.valueOf(grouping))
                Text(stringResource(R.string.rpt_forecast_note))
                val total=Money(groups.fold(0L){sum,g->Math.addExact(sum,g.forecast.minor)},selection.currency)
                AmountRow(R.string.rpt_forecast_total,total,"report_upcoming_total",true)
                val expectedIncome = Money(groups.fold(0L) { sum, g -> Math.addExact(sum, g.originalByKind[ExpectedKind.INCOME]?.minor ?: 0L) }, selection.currency)
                AmountRow(R.string.rpt_scheduled_income,expectedIncome,"report_upcoming_income")
                AmountRow(R.string.rpt_net,expectedIncome-total,"report_upcoming_net",true)
                if(groups.isEmpty())Text(stringResource(R.string.rpt_empty))
                groups.forEach {g->
                    Text(g.start.toString(),style=MaterialTheme.typography.titleMedium,modifier=Modifier.testTag("report_due_group_${g.start}"))
                    AmountRow(R.string.rpt_forecast_total,g.forecast,"report_due_total_${g.start}")
                    g.originalByKind.forEach {(kind,amount)->AmountRow(when(kind){ExpectedKind.INCOME->R.string.rpt_scheduled_income;ExpectedKind.CHECK->R.string.rpt_checks;ExpectedKind.DEBT->R.string.rpt_payable;ExpectedKind.BILL->R.string.rpt_bills;ExpectedKind.INSTALLMENT->R.string.rpt_installments},amount,"report_due_kind_${g.start}_${kind.name}")}
                    g.items.forEach {item->TextButton({onExpected(item)},modifier=Modifier.testTag("report_expected_${item.kind}_${item.id}")){Text(item.title.ifBlank { stringResource(R.string.scheduled_income_title) });Text(formatMoney(item.amount))}}
                }
                if(snapshot.schedule.issues.isNotEmpty()) {
                    Text(stringResource(R.string.rpt_repair_note))
                    snapshot.schedule.issues.forEach {issue->TextButton({onRepair(issue.id)},modifier=Modifier.testTag("report_repair_${issue.id}")){Text(issue.title)}}
                }
            }
            ReportKind.DEBTS->{
                Text(stringResource(R.string.rpt_debt_note))
                val rows=ReportGrouping.debts(snapshot.debts,selection.currency,period)
                for(direction in DebtDirection.entries){
                    Text(stringResource(if(direction==DebtDirection.PAYABLE)R.string.rpt_payable else R.string.rpt_receivable),style=MaterialTheme.typography.titleMedium)
                    val selected=rows.filter {it.direction==direction}
                    val total=Money(selected.fold(0L){sum,r->Math.addExact(sum,r.remaining.minor)},selection.currency)
                    AmountRow(R.string.rpt_remaining,total,"report_debt_total_${direction.name}",true)
                    if(selected.isEmpty())Text(stringResource(R.string.rpt_empty))
                    selected.forEach {row->
                        Text(row.person,style=MaterialTheme.typography.titleMedium,modifier=Modifier.testTag("report_person_${row.direction}_${row.debts.first().id}"))
                        Text(formatMoney(row.remaining));Text(stringResource(R.string.rpt_oldest_due,row.earliestDue?.toString() ?: stringResource(R.string.rpt_no_due)))
                        row.debts.forEach {debt->TextButton({onDebt(debt.id)},modifier=Modifier.testTag("report_debt_${debt.id}")){Text(formatMoney(debt.remaining))}}
                    }
                }
            }
        }
    }
}
@Composable internal fun AmountRow(label:Int,amount:Money,tag:String,large:Boolean=false) {
    val financial=app.daftar.designsystem.DaftarThemeTokens.financial
    val color=when(label){
        R.string.rpt_net->if(amount.minor>=0)financial.moneyIn else financial.moneyOut
        R.string.rpt_total_in,R.string.rpt_income,R.string.rpt_income_part,R.string.rpt_scheduled_income->financial.moneyIn
        R.string.rpt_total_out,R.string.rpt_expense,R.string.rpt_expense_part,R.string.rpt_principal_paid->financial.moneyOut
        else->MaterialTheme.colorScheme.onSurface
    }
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants=true){}.testTag(tag),horizontalArrangement=Arrangement.SpaceBetween){
        Text(stringResource(label),modifier=Modifier.weight(1f))
        Text(if(label==R.string.rpt_net)app.daftar.ui.formatSignedMoney(amount) else formatMoney(amount),color=color,style=if(large)MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge)
    }
}
@Composable private fun Summary(snapshot:ReportSnapshot,includeFuture:Boolean,onReview:()->Unit,onExpected:(ExpectedItem)->Unit) {
    val s=snapshot.summary
    val forecast=snapshot.monthlyForecast ?: app.daftar.domain.metrics.MonthlyForecast.empty(s.totals.currency)
    val t=if(includeFuture)forecast.addTo(s.totals) else s.totals
    Text(stringResource(R.string.rpt_into_balance),style=MaterialTheme.typography.titleMedium)
    AmountRow(R.string.rpt_total_in,t.totalIn,"report_total_in",true)
    AmountRow(R.string.rpt_income_part,t.income,"report_income")
    AmountRow(R.string.rpt_principal_received,t.principalIn,"report_principal_in")
    Text(stringResource(R.string.rpt_out_of_balance),style=MaterialTheme.typography.titleMedium)
    AmountRow(R.string.rpt_total_out,t.totalOut,"report_total_out",true)
    AmountRow(R.string.rpt_expense_part,t.expense,"report_expense")
    AmountRow(R.string.rpt_principal_paid,t.principalOut,"report_principal_out")
    AmountRow(R.string.rpt_review_part,t.unclassifiedOut,"report_review_amount")
    TextButton(onReview,enabled=s.reviewCount>0,modifier=Modifier.testTag("report_open_review")){Text(stringResource(R.string.rpt_review_count,s.reviewCount))}
    AmountRow(R.string.rpt_net,t.netChange,"report_net",true)
    Text(stringResource(R.string.rpt_net_formula))
    AmountRow(R.string.rpt_assumed,s.assumedOut,"report_assumed")
    Text(stringResource(R.string.rpt_assumed_count,s.assumedCount),modifier=Modifier.testTag("report_assumed_count"))
    if(forecast.income.minor>0) AmountRow(R.string.rpt_scheduled_income,forecast.income,"report_scheduled_income")
    val expected=snapshot.schedule.expected.filter { it.kind != ExpectedKind.INCOME && !it.settled && it.dueDate in snapshot.period && it.amount.currency==t.currency }
        .distinctBy { it.kind to it.id }
    if(expected.isNotEmpty()) {
        Text(stringResource(R.string.rpt_month_commitments),style=MaterialTheme.typography.titleMedium,modifier=Modifier.testTag("report_month_commitments"))
        Text(stringResource(R.string.rpt_month_commitments_note))
        expected.groupBy { it.kind }.toSortedMap(compareBy { it.ordinal }).forEach { (kind,items)->
            val amount=Money(items.fold(0L){sum,item->Math.addExact(sum,item.amount.minor)},t.currency)
            val label=when(kind){ExpectedKind.INCOME->R.string.rpt_scheduled_income;ExpectedKind.CHECK->R.string.rpt_checks_as_commitment;ExpectedKind.DEBT->R.string.rpt_payable;ExpectedKind.BILL->R.string.rpt_bills;ExpectedKind.INSTALLMENT->R.string.rpt_installments}
            AmountRow(label,amount,"report_month_commitment_${kind.name}")
            items.forEach { item ->
                TextButton({ onExpected(item) }, modifier = Modifier.fillMaxWidth().testTag("report_month_commitment_item_${kind.name}_${item.id}")) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(item.title, modifier = Modifier.weight(1f))
                            Text(formatMoney(item.amount))
                        }
                }
            }
        }
    }
}
@Composable private fun CategoryReport(snapshot:ReportSnapshot,income:Boolean,includeFuture:Boolean) {
    val summary=snapshot.summary
    val rows=if(income)summary.incomeCategories else summary.expenseCategories
    val future = snapshot.monthlyForecast ?: MonthlyForecast.empty(summary.totals.currency)
    val expected = if(income) future.income else future.expense
    val actual = if(income)summary.totals.income else summary.totals.expense
    val total = actual + if(includeFuture) expected else Money.zero(actual.currency)
    AmountRow(if(income)R.string.rpt_income else R.string.rpt_expense,total,"report_category_total",true)
    Text(stringResource(R.string.rpt_category_note))
    if(expected.minor > 0) {
        AmountRow(if(income)R.string.rpt_scheduled_income else R.string.rpt_month_commitments,expected,"report_category_expected")
    }
    if(rows.isEmpty() && (!includeFuture || expected.minor == 0L))Text(stringResource(R.string.rpt_empty),modifier=Modifier.testTag("report_category_empty"))
    rows.forEach {row->
        val category=snapshot.categories.find {it.id==row.categoryId}
        Text(category?.let {categoryName(it)} ?: stringResource(R.string.rpt_uncategorized),modifier=Modifier.testTag("report_category_${row.categoryId}"))
        Text(formatMoney(row.amount))
        val points=row.basisPoints(total)
        Text(stringResource(R.string.rpt_percent,points/100,points%100))
        LinearProgressIndicator(progress={points.toFloat()/10_000f},modifier=Modifier.fillMaxWidth().height(8.dp).testTag("report_bar_${row.categoryId}"))
    }
}
