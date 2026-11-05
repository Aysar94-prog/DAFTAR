package app.daftar.feature.transactions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.daftar.R
import app.daftar.data.db.CategoryEntity
import app.daftar.data.db.MovementWithState
import app.daftar.domain.metrics.ExpectedItem
import app.daftar.domain.metrics.ExpectedKind
import app.daftar.domain.metrics.Period
import app.daftar.domain.metrics.CategoryTotal
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Movement
import app.daftar.feature.reports.ReportsViewModel
import app.daftar.ui.categoryName
import app.daftar.ui.formatMoney
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

private data class SummaryRow(val categoryId: String?, val amount: Money)

@Composable
internal fun MovementSummaryContent(
    vm: ReportsViewModel,
    onMovement: (String) -> Unit,
    onObligation: (String) -> Unit,
    onCheck: (String) -> Unit,
    onDebt: (String) -> Unit,
    onIncome: (String) -> Unit,
) {
    val today = vm.graph.clock.today()
    var rangeName by rememberSaveable { mutableStateOf(SummaryRange.MONTH.name) }
    val range = SummaryRange.valueOf(rangeName)
    var anchor by rememberSaveable { mutableStateOf(today.toString()) }
    val anchorDate = runCatching { LocalDate.parse(anchor) }.getOrDefault(today)
    var customFrom by rememberSaveable { mutableStateOf(today.withDayOfMonth(1).toString()) }
    var customUntil by rememberSaveable { mutableStateOf(today.toString()) }
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var categorySelected by rememberSaveable { mutableStateOf(false) }
    val period = remember(range, anchorDate, customFrom, customUntil) {
        summaryPeriod(range, anchorDate, customFrom, customUntil)
    }
    val validCustomRange = range != SummaryRange.CUSTOM || runCatching {
        Period(LocalDate.parse(customFrom), LocalDate.parse(customUntil))
    }.isSuccess
    val selection by vm.selection.collectAsStateWithLifecycle()
    val currencies by vm.currencies.collectAsStateWithLifecycle()
    val incomeTab by vm.categoryIncome.collectAsStateWithLifecycle()
    val includeFuture by vm.includeFutureInMonth.collectAsStateWithLifecycle()
    val load by vm.state.collectAsStateWithLifecycle()
    val obligations by remember(vm) { vm.graph.db.obligationDao().observeAll() }
        .collectAsState(initial = emptyList())

    LaunchedEffect(period) { vm.period(period.start.toString(), period.endInclusive.toString()) }
    LaunchedEffect(period, incomeTab, selection.currency.code) {
        selectedCategory = null
        categorySelected = false
    }

    Column(Modifier.fillMaxSize().testTag("tx_summary")) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            SummaryRange.entries.forEach { option ->
                FilterChip(range == option, {
                    rangeName = option.name
                    anchor = today.toString()
                }, label = { Text(stringResource(option.label())) },
                    modifier = Modifier.heightIn(min = 44.dp).testTag("tx_summary_range_${option.name}"))
            }
        }
        if (range == SummaryRange.CUSTOM) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(customFrom, { customFrom = it }, label = { Text(stringResource(R.string.rpt_from)) },
                    singleLine = true, modifier = Modifier.weight(1f).testTag("tx_summary_from"))
                OutlinedTextField(customUntil, { customUntil = it }, label = { Text(stringResource(R.string.rpt_until)) },
                    singleLine = true, modifier = Modifier.weight(1f).testTag("tx_summary_until"))
            }
            if (!validCustomRange) Text(stringResource(R.string.tx_summary_invalid_range),
                color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp).testTag("tx_summary_invalid_range"))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { anchor = shiftAnchor(anchorDate, range, -1).toString() },
                enabled = range != SummaryRange.CUSTOM, modifier = Modifier.testTag("tx_summary_previous")) { Text("‹") }
            Text("${period.start} — ${period.endInclusive}", modifier = Modifier.testTag("tx_summary_period"))
            TextButton(onClick = { anchor = shiftAnchor(anchorDate, range, 1).toString() },
                enabled = range != SummaryRange.CUSTOM, modifier = Modifier.testTag("tx_summary_next")) { Text("›") }
        }
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(incomeTab, { vm.income(true) }, label = { Text(stringResource(R.string.rpt_income)) },
                modifier = Modifier.testTag("tx_summary_income"))
            FilterChip(!incomeTab, { vm.income(false) }, label = { Text(stringResource(R.string.rpt_expense)) },
                modifier = Modifier.testTag("tx_summary_expense"))
            currencies.forEach { currency ->
                FilterChip(selection.currency.code == currency.code, { vm.chooseCurrency(currency.code) },
                    label = { Text(currency.code) }, modifier = Modifier.testTag("tx_summary_currency_${currency.code}"))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!includeFuture, { vm.includeFuture(false) }, label = { Text(stringResource(R.string.month_view_actual)) },
                modifier = Modifier.testTag("tx_summary_actual"))
            FilterChip(includeFuture, { vm.includeFuture(true) }, label = { Text(stringResource(R.string.month_view_forecast)) },
                modifier = Modifier.testTag("tx_summary_scheduled"))
        }
        val snapshot = load.snapshot?.takeIf { it.period == period && it.summary.totals.currency == selection.currency }
        when {
            load.error -> Text(stringResource(R.string.rpt_error), modifier = Modifier.padding(16.dp))
            snapshot == null -> androidx.compose.material3.CircularProgressIndicator(Modifier.padding(16.dp).testTag("tx_summary_loading"))
            else -> {
                val summary = snapshot.summary
                val actualCategories = if (incomeTab) summary.incomeCategories else summary.expenseCategories
                val actualTotal = if (incomeTab) summary.totals.income else summary.totals.expense
                val actualByCategory = actualCategories.associate { it.categoryId to it.amount.minor }.toMutableMap()
                val actualMovements = snapshot.schedule.movements.filter { movement ->
                    !movement.reversed && movement.effectiveDate in period && !movement.effectiveDate.isAfter(today) &&
                        (if (incomeTab) movement.classification == Classification.INCOME
                        else movement.classification == Classification.EXPENSE) &&
                        movement.amount.currency == selection.currency
                }
                val expected = if (includeFuture) snapshot.schedule.expected.filter { item ->
                    !item.settled && item.dueDate in period && item.dueDate.isAfter(today) && item.amount.currency == selection.currency &&
                        if (incomeTab) item.kind == ExpectedKind.INCOME
                        else item.kind == ExpectedKind.BILL || item.kind == ExpectedKind.INSTALLMENT
                }.distinctBy { it.kind to it.id } else emptyList()
                val categoryByObligation = obligations.associate { it.id to it.categoryId }
                val futureByCategory = mutableMapOf<String?, Long>()
                expected.forEach { item ->
                    val category = if (item.kind == ExpectedKind.INCOME) null else categoryByObligation[item.id]
                    futureByCategory[category] = Math.addExact(futureByCategory[category] ?: 0L, item.amount.minor)
                }
                val totalMinor = expected.fold(actualTotal.minor) { sum, item -> Math.addExact(sum, item.amount.minor) }
                val total = Money(totalMinor, selection.currency)
                val ids = (actualByCategory.keys + futureByCategory.keys).distinct()
                val rows = ids.map { id ->
                    SummaryRow(id, Money(Math.addExact(actualByCategory[id] ?: 0L, futureByCategory[id] ?: 0L), selection.currency))
                }.filter { it.amount.minor > 0 }.sortedWith(compareByDescending<SummaryRow> { it.amount.minor }.thenBy { it.categoryId.orEmpty() })
                val categories = snapshot.categories.associateBy { it.id }
                LazyColumn(Modifier.fillMaxSize().testTag("tx_summary_results")) {
                    item(key = "summary-total") {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                            Text(stringResource(if (incomeTab) R.string.rpt_income else R.string.rpt_expense),
                                style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                            Text(formatMoney(total), style = MaterialTheme.typography.headlineMedium,
                                modifier = Modifier.testTag("tx_summary_total"))
                            if (includeFuture) Text(stringResource(R.string.tx_summary_includes_scheduled),
                                style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("tx_summary_future_note"))
                            SummaryAnalytics(vm, snapshot, period, range, selection.currency, incomeTab, includeFuture, today)
                            if (rows.isEmpty()) Text(stringResource(R.string.rpt_empty), modifier = Modifier.padding(vertical = 12.dp))
                        }
                    }
                    items(rows, key = { "category_${it.categoryId ?: "none"}" }) { row ->
                        val category = row.categoryId?.let(categories::get)
                        val title = if (category != null) categoryName(category) else stringResource(R.string.rpt_uncategorized)
                        val points = CategoryTotal(row.categoryId, row.amount).basisPoints(total).coerceIn(0, 10_000)
                        Column(Modifier.fillMaxWidth().clickable {
                            selectedCategory = row.categoryId
                            categorySelected = true
                        }.padding(horizontal = 20.dp, vertical = 9.dp).testTag("tx_summary_category_${row.categoryId ?: "none"}")) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(title, modifier = Modifier.weight(1f))
                                Text(formatMoney(row.amount))
                                Text(stringResource(R.string.rpt_percent, points / 100, points % 100), modifier = Modifier.padding(start = 8.dp))
                            }
                            LinearProgressIndicator({ points / 10_000f }, Modifier.fillMaxWidth().height(6.dp))
                        }
                    }
                    val selected = selectedCategory
                    if (categorySelected) {
                        item(key = "category-detail-heading") {
                            val category = selected?.let(categories::get)
                            val title = if (category != null) categoryName(category) else stringResource(R.string.rpt_uncategorized)
                            Text(title, style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { heading() })
                        }
                        val movements = actualMovements.filter { it.category?.id == selected }
                        items(movements, key = { "movement_${it.id}" }) { SummaryMovementRow(it, categories, onMovement) }
                        expected.filter { item ->
                            (if (item.kind == ExpectedKind.INCOME) null else categoryByObligation[item.id]) == selected
                    }.forEach { expectedItem ->
                            item(key = "expected_${expectedItem.kind}_${expectedItem.id}") {
                                ExpectedSummaryRow(expectedItem, onObligation, onCheck, onDebt, onIncome)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpectedSummaryRow(item: ExpectedItem, onObligation: (String) -> Unit, onCheck: (String) -> Unit,
    onDebt: (String) -> Unit, onIncome: (String) -> Unit) {
    val open = {
        when (item.kind) {
            ExpectedKind.BILL, ExpectedKind.INSTALLMENT -> onObligation(item.id)
            ExpectedKind.CHECK -> onCheck(item.id)
            ExpectedKind.DEBT -> onDebt(item.id)
            ExpectedKind.INCOME -> onIncome(item.id)
        }
    }
    TextButton(open, modifier = Modifier.fillMaxWidth().testTag("tx_summary_expected_${item.id}")) {
        Text(item.title, Modifier.weight(1f)); Text(formatMoney(item.amount)); Text(item.dueDate.toString())
    }
}

private fun summaryPeriod(range: SummaryRange, anchor: LocalDate, from: String, until: String): Period = when (range) {
    SummaryRange.DAY -> Period(anchor, anchor)
    SummaryRange.WEEK -> {
        val start = anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY))
        Period(start, start.plusDays(6))
    }
    SummaryRange.MONTH -> Period.month(YearMonth.from(anchor))
    SummaryRange.YEAR -> Period(LocalDate.of(anchor.year, 1, 1), LocalDate.of(anchor.year, 12, 31))
    SummaryRange.CUSTOM -> runCatching { Period(LocalDate.parse(from), LocalDate.parse(until)) }
        .getOrElse { Period(anchor, anchor) }
}

private fun shiftAnchor(anchor: LocalDate, range: SummaryRange, delta: Long): LocalDate = when (range) {
    SummaryRange.DAY -> anchor.plusDays(delta)
    SummaryRange.WEEK -> anchor.plusWeeks(delta)
    SummaryRange.MONTH -> anchor.plusMonths(delta)
    SummaryRange.YEAR -> anchor.plusYears(delta)
    SummaryRange.CUSTOM -> anchor
}

private fun SummaryRange.label(): Int = when (this) {
    SummaryRange.DAY -> R.string.tx_summary_day
    SummaryRange.WEEK -> R.string.tx_summary_week
    SummaryRange.MONTH -> R.string.tx_summary_month
    SummaryRange.YEAR -> R.string.tx_summary_year
    SummaryRange.CUSTOM -> R.string.tx_summary_custom
}

@Composable
private fun SummaryMovementRow(movement: Movement, categories: Map<String, CategoryEntity>, onOpen: (String) -> Unit) {
    val title = movement.category?.id?.let(categories::get)?.let { categoryName(it) }
        ?: stringResource(if (movement.classification == Classification.INCOME) R.string.class_income else R.string.class_expense)
    val incoming = movement.classification == Classification.INCOME
    val financial = app.daftar.designsystem.DaftarThemeTokens.financial
    Row(Modifier.fillMaxWidth().clickable { onOpen(movement.id) }.padding(horizontal = 20.dp, vertical = 10.dp)
        .testTag("tx_summary_movement_${movement.id}"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(movement.effectiveDate.toString(), style = MaterialTheme.typography.bodySmall)
            movement.note?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1) }
        }
        Text(formatMoney(movement.amount), color = if (incoming) financial.moneyIn else financial.moneyOut)
    }
}
