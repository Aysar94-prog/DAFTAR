package app.daftar.feature.transactions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import app.daftar.feature.timeline.TimelineContent
import app.daftar.ui.ViewSwitch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.data.db.CategoryEntity
import app.daftar.data.db.MovementWithState
import app.daftar.designsystem.DaftarThemeTokens
import app.daftar.designsystem.EmptyState
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.domain.movement.Classification
import app.daftar.domain.movement.Direction
import app.daftar.root.LedgerGraph
import app.daftar.ui.categoryName
import app.daftar.ui.classificationLabel
import app.daftar.ui.formatMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/** FR-TXN-09 filters. REVIEW = "other payment — review"; ASSUMED = auto-paid checks (from M04). */
enum class TypeFilter { ALL, INCOME, EXPENSE, PRINCIPAL, REVIEW, ASSUMED }

data class TxFilters(val type: TypeFilter = TypeFilter.ALL, val currency: Currency? = null, val query: String = "")

data class DayGroup(val date: String, val items: List<MovementWithState>, val totalsIn: List<Money>, val totalsOut: List<Money>)

data class TransactionsState(
    val loading: Boolean = true,
    val filters: TxFilters = TxFilters(),
    val currencies: List<Currency> = emptyList(),
    val categories: Map<String, CategoryEntity> = emptyMap(),
    val days: List<DayGroup> = emptyList(),
    val totalLive: Int = 0,
    val scheduledIncome: List<app.daftar.domain.metrics.ExpectedItem> = emptyList(),
)

/** SCR-06 (M02-P03-T03): live movements grouped by day; reversed ones live in SCR-09. */
@HiltViewModel
class TransactionsViewModel @Inject constructor(graph: LedgerGraph) : ViewModel() {

    private val filters = MutableStateFlow(TxFilters())

    val state: StateFlow<TransactionsState> = combine(
        graph.db.movementDao().observeAll(),
        graph.db.categoryDao().observeAll(),
        graph.db.currencyDao().observeAll(),
        filters,
        graph.timeline.observeSchedule(),
    ) { movements, categories, currencies, f, schedule ->
        val byId = categories.associateBy { it.id }
        val live = movements.filter { !it.reversed }
        val filtered = live.filter { matches(it, f, byId) }
        TransactionsState(
            loading = false,
            filters = f,
            currencies = currencies.mapNotNull { Currency.fromCode(it.code) },
            categories = byId,
            totalLive = live.size,
            scheduledIncome = schedule.expected.filter {
                it.kind == app.daftar.domain.metrics.ExpectedKind.INCOME && !it.settled &&
                    f.type in setOf(TypeFilter.ALL, TypeFilter.INCOME) &&
                    (f.currency == null || it.amount.currency == f.currency) &&
                    (f.query.isBlank() || "راتب دخل مجدول salary income".contains(f.query.trim(), ignoreCase = true))
            }.sortedBy { it.dueDate }.take(5),
            days = filtered.groupBy { it.effectiveDate }.map { (date, items) ->
                DayGroup(date, items, sumBy(items, Direction.IN), sumBy(items, Direction.OUT))
            },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TransactionsState())

    fun setType(type: TypeFilter) = filters.update { it.copy(type = type) }
    fun setCurrency(currency: Currency?) = filters.update { it.copy(currency = currency) }
    fun setQuery(query: String) = filters.update { it.copy(query = query) }

    companion object {
        fun matches(m: MovementWithState, f: TxFilters, categories: Map<String, CategoryEntity>): Boolean {
            val c = Classification.valueOf(m.classification)
            val typeOk = when (f.type) {
                TypeFilter.ALL -> true
                TypeFilter.INCOME -> c == Classification.INCOME
                TypeFilter.EXPENSE -> c == Classification.EXPENSE
                TypeFilter.PRINCIPAL -> c == Classification.PRINCIPAL_IN || c == Classification.PRINCIPAL_OUT
                TypeFilter.REVIEW -> c == Classification.OTHER_OUTFLOW
                TypeFilter.ASSUMED -> m.provenance == "AUTO_ASSUMED"
            }
            val currencyOk = f.currency == null || m.currency == f.currency.code
            val q = f.query.trim()
            val queryOk = q.isEmpty() || (m.note?.contains(q, ignoreCase = true) == true) ||
                (m.categoryId?.let { categories[it]?.customName?.contains(q, ignoreCase = true) } == true)
            return typeOk && currencyOk && queryOk
        }

        /** Daily totals per currency (never mixed, DR-11). */
        fun sumBy(items: List<MovementWithState>, direction: Direction): List<Money> =
            items.filter { it.direction == direction.name }.groupBy { it.currency }.mapNotNull { (code, list) ->
                val c = Currency.fromCode(code) ?: return@mapNotNull null
                Money(list.fold(0L) { acc, m -> Math.addExact(acc, m.amountMinor) }, c)
            }
    }
}

enum class TransactionsView { LIST, TIMELINE, SUMMARY }

@Composable
@OptIn(ExperimentalFoundationApi::class)
fun TransactionsScreen(
    viewModel: TransactionsViewModel,
    onOpen: (String) -> Unit,
    onOpenDeleted: () -> Unit,
    onOpenObligation: (String) -> Unit = {},
    onOpenCheck: (String) -> Unit = {}, onOpenDebt: (String) -> Unit = {}, onIncome: (String) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var view by rememberSaveable { mutableStateOf(TransactionsView.LIST) }
    Column(Modifier.fillMaxSize().testTag("screen_TRANSACTIONS")) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.tab_transactions), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).semantics { heading() })
            TextButton(onClick = onOpenDeleted, modifier = Modifier.testTag("open_deleted")) { Text(stringResource(R.string.tx_deleted)) }
        }
        ViewSwitch(TransactionsView.entries, view, { when(it) {
            TransactionsView.LIST -> R.string.view_list
            TransactionsView.TIMELINE -> R.string.view_timeline
            TransactionsView.SUMMARY -> R.string.view_summary
        } }) { view = it }
        if (view == TransactionsView.SUMMARY) {
            MovementSummaryContent(
                hiltViewModel(key = "transactions-summary"), onOpen,
                onOpenObligation, onOpenCheck, onOpenDebt, onIncome,
            )
            return@Column
        }
        if (view == TransactionsView.TIMELINE) {
            TimelineContent(hiltViewModel(), onOpenMovement = onOpen, onOpenObligation = onOpenObligation, onOpenCheck = onOpenCheck, onOpenDebt = onOpenDebt, onIncome = onIncome)
            return@Column
        }
        OutlinedTextField(
            value = state.filters.query,
            onValueChange = viewModel::setQuery,
            label = { Text(stringResource(R.string.tx_search)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("tx_search"),
        )
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TypeFilter.entries.forEach { t ->
                FilterChip(selected = state.filters.type == t, onClick = { viewModel.setType(t) }, label = { Text(stringResource(t.label())) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("filter_${t.name}"))
            }
            if (state.currencies.size > 1) state.currencies.forEach { c ->
                FilterChip(selected = state.filters.currency == c,
                    onClick = { viewModel.setCurrency(if (state.filters.currency == c) null else c) }, label = { Text(c.code) },
                    modifier = Modifier.heightIn(min = 48.dp))
            }
        }
        when {
            state.loading -> Unit
            state.totalLive == 0 && state.scheduledIncome.isEmpty() -> EmptyState(stringResource(R.string.tx_empty), null, null)
            state.days.isEmpty() && state.scheduledIncome.isEmpty() -> EmptyState(stringResource(R.string.tx_no_results), null, null)
            else -> LazyColumn(
                Modifier.fillMaxSize().testTag("tx_list"),
                state = rememberLazyListState(cacheWindow = remember {
                    LazyLayoutCacheWindow(aheadFraction = 2f, behindFraction = 0.5f)
                }),
            ) {
                if (state.scheduledIncome.isNotEmpty()) {
                    item(key = "scheduled_income_header") { Text(stringResource(R.string.scheduled_income_title), modifier = Modifier.padding(16.dp)) }
                    items(state.scheduledIncome, key = { "scheduled_${it.id}" }, contentType = { "scheduled_income" }) { item ->
                        TextButton({ onIncome(item.id) }, modifier = Modifier.fillMaxWidth().testTag("tx_scheduled_${item.id}")) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(stringResource(R.string.scheduled_income_title), modifier = Modifier.weight(1f))
                                Text(app.daftar.ui.formatSignedMoney(item.amount))
                                Text(item.dueDate.toString())
                            }
                        }
                    }
                }
                state.days.forEach { day ->
                    item(key = "day_${day.date}", contentType = "day_header") { DayHeader(day) }
                    items(day.items, key = { it.id }, contentType = { "movement" }) { m -> MovementRow(m, state.categories, onOpen) }
                }
            }
        }
    }
}

@Composable
private fun DayHeader(day: DayGroup) {
    val inText = day.totalsIn.joinToString(" · ") { formatMoney(it) }
    val outText = day.totalsOut.joinToString(" · ") { formatMoney(it) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        HorizontalDivider()
        Text(day.date, style = MaterialTheme.typography.labelLarge, modifier = Modifier.semantics { heading() })
        if (inText.isNotEmpty()) Text(stringResource(R.string.tx_day_in, inText), style = MaterialTheme.typography.labelMedium)
        if (outText.isNotEmpty()) Text(stringResource(R.string.tx_day_out, outText), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun MovementRow(m: MovementWithState, categories: Map<String, CategoryEntity>, onOpen: (String) -> Unit) {
    val c = Classification.valueOf(m.classification)
    val title = m.categoryId?.let { categories[it] }?.let { categoryName(it) } ?: stringResource(classificationLabel(c))
    val amount = formatMoney(Money(m.amountMinor, Currency.fromCode(m.currency) ?: Currency.USD))
    val incoming = m.direction == Direction.IN.name
    val colors = DaftarThemeTokens.financial
    val directionWord = stringResource(if (incoming) R.string.dir_in else R.string.dir_out)
    val kind = stringResource(classificationLabel(c))
    val description = listOfNotNull(kind, title.takeIf { it != kind }, amount, m.effectiveDate, m.note).joinToString("، ")
    Row(
        Modifier.fillMaxWidth().clickable { onOpen(m.id) }.padding(horizontal = 16.dp, vertical = 12.dp)
            // One spoken sentence per row (05 SCR-06); the test tag must live in the same semantics block,
            // because clearAndSetSemantics drops the semantics of every modifier inside it.
            .clearAndSetSemantics { contentDescription = description; testTag = "tx_row_${m.id}" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            m.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 1) }
            if (c == Classification.OTHER_OUTFLOW) Text(stringResource(R.string.badge_review), color = colors.review, style = MaterialTheme.typography.labelMedium)
            if (m.provenance == "AUTO_ASSUMED") Text(stringResource(R.string.badge_assumed), color = colors.assumed, style = MaterialTheme.typography.labelMedium)
        }
        Text("$directionWord $amount", color = if (incoming) colors.moneyIn else colors.moneyOut, style = MaterialTheme.typography.titleMedium)
    }
}

private fun TypeFilter.label(): Int = when (this) {
    TypeFilter.ALL -> R.string.filter_all
    TypeFilter.INCOME -> R.string.class_income
    TypeFilter.EXPENSE -> R.string.class_expense
    TypeFilter.PRINCIPAL -> R.string.filter_principal
    TypeFilter.REVIEW -> R.string.filter_review
    TypeFilter.ASSUMED -> R.string.badge_assumed
}
