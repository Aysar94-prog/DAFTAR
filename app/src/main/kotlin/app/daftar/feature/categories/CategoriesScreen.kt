package app.daftar.feature.categories

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.daftar.R
import app.daftar.data.db.CategoryEntity
import app.daftar.data.db.CategoryMonthlyBudgetEntity
import app.daftar.data.db.CheckEntity
import app.daftar.data.db.MovementWithState
import app.daftar.data.db.ObligationEntity
import app.daftar.data.db.UserCurrencyEntity
import app.daftar.data.ops.CategoryError
import app.daftar.data.ops.CategoryResult
import app.daftar.domain.movement.CategoryKind
import app.daftar.domain.money.AmountParser
import app.daftar.domain.money.Currency
import app.daftar.domain.money.Money
import app.daftar.root.LedgerGraph
import app.daftar.ui.categoryName
import app.daftar.ui.formatMoney
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.YearMonth
import java.math.BigDecimal

/** SCR-36 (M02-P03-T04): create, rename, archive, merge, delete-if-unused; "other" is locked. */
@HiltViewModel
class CategoriesViewModel @Inject constructor(private val graph: LedgerGraph) : ViewModel() {
    val currentMonth: String get() = java.time.YearMonth.from(graph.clock.today()).toString()
    fun today(): String = graph.clock.today().toString()

    val categories: StateFlow<List<CategoryEntity>> = graph.db.categoryDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val budgets = graph.db.categoryMonthlyBudgetDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val currencies = graph.db.currencyDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val movements = graph.db.movementDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val obligations = graph.db.obligationDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val checks = graph.db.checkDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _message = MutableStateFlow<CategoryError?>(null)
    val message: StateFlow<CategoryError?> = _message.asStateFlow()

    private fun run(block: suspend () -> CategoryResult) {
        viewModelScope.launch { _message.value = (block() as? CategoryResult.Refused)?.error }
    }

    fun create(kind: CategoryKind, name: String) = run { graph.categories.create(kind, name, icon = "label", color = "#607D8B") }
    fun rename(c: CategoryEntity, name: String) = run { graph.categories.update(c.id, name, c.icon, c.color) }
    fun updateIcon(c: CategoryEntity, icon: String) = run { graph.categories.updateIcon(c.id, icon) }
    fun setBudget(c: CategoryEntity, currency: String, month: String, amount: Long, forward: Boolean) =
        run { graph.categories.setMonthlyBudget(c.id, currency, month, amount, forward) }
    fun archive(c: CategoryEntity) = run { graph.categories.archive(c.id) }
    fun unarchive(c: CategoryEntity) = run { graph.categories.unarchive(c.id) }
    fun delete(c: CategoryEntity) = run { graph.categories.deleteIfUnused(c.id) }
    fun merge(source: CategoryEntity, target: CategoryEntity) = run { graph.categories.merge(source.id, target.id) }
    fun dismissMessage() {
        _message.value = null
    }
}

@Composable
fun CategoriesScreen(viewModel: CategoriesViewModel, onBack: () -> Unit) {
    val all by viewModel.categories.collectAsStateWithLifecycle()
    val budgets by viewModel.budgets.collectAsStateWithLifecycle()
    val currencies by viewModel.currencies.collectAsStateWithLifecycle()
    val movements by viewModel.movements.collectAsStateWithLifecycle()
    val obligations by viewModel.obligations.collectAsStateWithLifecycle()
    val checks by viewModel.checks.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var addKind by rememberSaveable { mutableStateOf<CategoryKind?>(null) }
    var monthText by rememberSaveable { mutableStateOf(viewModel.currentMonth) }
    var currencyCode by rememberSaveable { mutableStateOf<String?>(null) }
    val currentMonth = runCatching { YearMonth.parse(monthText) }.getOrDefault(YearMonth.parse(viewModel.currentMonth))
    val activeCurrency = currencies.firstOrNull { it.code == currencyCode } ?: currencies.firstOrNull { it.isDefault } ?: currencies.firstOrNull()
    val resolved = budgets.groupBy { it.categoryId to it.currency }.mapValues { (_, rows) ->
        rows.filter { it.effectiveMonth <= currentMonth.toString() && (it.effectiveMonth == currentMonth.toString() || it.applyForward) }
            .maxByOrNull { it.effectiveMonth }
    }
    val spentByCategory = movements.asSequence().filter { !it.reversed && it.classification == "EXPENSE" && it.currency == activeCurrency?.code && it.effectiveDate.startsWith(currentMonth.toString()) }
        .filter { it.effectiveDate <= viewModel.today() }.groupBy { it.categoryId }.mapValues { (_, rows) -> rows.fold(0L) { sum, row -> Math.addExact(sum, row.amountMinor) } }
    val expectedByCategory = buildMap<String?, Long> {
        obligations.asSequence().filter { it.status in setOf("PENDING", "POSTPONED") && it.currency == activeCurrency?.code && it.dueDate.startsWith(currentMonth.toString()) }
            .groupBy { it.categoryId }.forEach { (id, rows) -> put(id, rows.fold(0L) { sum, row -> Math.addExact(sum, row.expectedAmountMinor) }) }
        checks.asSequence().filter { it.status in setOf("UPCOMING", "POSTPONED") && it.classification == "EXPENSE" && it.currency == activeCurrency?.code && it.dueDate?.startsWith(currentMonth.toString()) == true && it.amountMinor != null }
            .groupBy { it.categoryId }.forEach { (id, rows) -> put(id, Math.addExact(get(id) ?: 0L, rows.fold(0L) { sum, row -> Math.addExact(sum, requireNotNull(row.amountMinor)) })) }
    }
    Surface(Modifier.fillMaxSize().testTag("screen_categories")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp)) {
                TextButton(onClick = onBack) { Text(stringResource(R.string.action_back)) }
            }
            Text(stringResource(R.string.categories_title), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 16.dp).semantics { heading() })
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { monthText = currentMonth.minusMonths(1).toString() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("‹") }
                Text(monthText, modifier = Modifier.padding(top = 12.dp))
                TextButton(onClick = { monthText = currentMonth.plusMonths(1).toString() }, modifier = Modifier.heightIn(min = 48.dp)) { Text("›") }
            }
            if (currencies.size > 1) FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                currencies.forEach { c -> FilterChip(selected = activeCurrency?.code == c.code, onClick = { currencyCode = c.code }, label = { Text(c.code) }) }
            }
            message?.let {
                Text(stringResource(it.messageRes()), color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(16.dp).clickable { viewModel.dismissMessage() }.testTag("category_message"))
            }
            LazyColumn(Modifier.weight(1f).testTag("categories_list")) {
                for (kind in CategoryKind.entries) {
                    item(key = "header_$kind") {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(if (kind == CategoryKind.INCOME) R.string.class_income else R.string.class_expense),
                                style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                            TextButton(onClick = { addKind = kind }, modifier = Modifier.testTag("add_category_${kind.name}")) {
                                Text(stringResource(R.string.categories_add))
                            }
                        }
                    }
                    items(all.filter { it.kind == kind.name }, key = { it.id }) { c ->
                        Row(Modifier.fillMaxWidth().clickable { selectedId = c.id }.padding(horizontal = 24.dp, vertical = 12.dp)
                            .testTag("category_row_${c.id}")) {
                            Column(Modifier.weight(1f)) {
                                Text(categoryName(c))
                                if (kind == CategoryKind.EXPENSE && activeCurrency != null) {
                                    val budget = resolved[c.id to activeCurrency.code]
                                    if (budget != null) {
                                        val spent = spentByCategory[c.id] ?: 0L
                                        val left = budget.amountMinor - spent
                                        val percent = if (budget.amountMinor == 0L) { if (spent == 0L) 0 else 101 } else (spent.toDouble() * 100.0 / budget.amountMinor).toInt()
                                        Text(stringResource(R.string.category_budget_status,
                                            formatMoney(Money(spent, requireNotNull(Currency.fromCode(activeCurrency.code)))),
                                            formatMoney(Money(budget.amountMinor, requireNotNull(Currency.fromCode(activeCurrency.code)))),
                                            formatMoney(Money(left, requireNotNull(Currency.fromCode(activeCurrency.code)))), percent),
                                            color = if (left < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                                            style = MaterialTheme.typography.bodySmall)
                                        LinearProgressIndicator(progress = { (percent.coerceAtMost(100) / 100f) }, modifier = Modifier.fillMaxWidth())
                                        expectedByCategory[c.id]?.takeIf { it > 0 }?.let { expected ->
                                            val projected = Math.addExact(spent, expected)
                                            Text(stringResource(R.string.category_budget_expected,
                                                formatMoney(Money(expected, requireNotNull(Currency.fromCode(activeCurrency.code)))),
                                                formatMoney(Money(projected, requireNotNull(Currency.fromCode(activeCurrency.code))))),
                                                color = if (projected > budget.amountMinor) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                                style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                            if (c.archivedAt != null) Text(stringResource(R.string.categories_archived), style = MaterialTheme.typography.labelMedium)
                            if (c.isSystemOther) Text(stringResource(R.string.categories_locked), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
    addKind?.let { kind ->
        NameDialog(title = stringResource(R.string.categories_add), initial = "", onDismiss = { addKind = null }) {
            viewModel.create(kind, it); addKind = null
        }
    }
    all.firstOrNull { it.id == selectedId }?.let { c ->
        CategoryActions(c, all.filter { it.kind == c.kind && it.id != c.id && it.archivedAt == null }, viewModel,
            currencies, budgets, onDismiss = { selectedId = null })
    }
}

@Composable
private fun CategoryActions(c: CategoryEntity, mergeTargets: List<CategoryEntity>, vm: CategoriesViewModel,
    currencies: List<UserCurrencyEntity>, budgets: List<CategoryMonthlyBudgetEntity>, onDismiss: () -> Unit) {
    var renaming by rememberSaveable { mutableStateOf(false) }
    var merging by rememberSaveable { mutableStateOf(false) }
    var editingBudget by rememberSaveable { mutableStateOf(false) }
    var choosingIcon by rememberSaveable { mutableStateOf(false) }
    val name = categoryName(c, decorated = false)
    if (renaming) {
        NameDialog(stringResource(R.string.categories_rename), name, onDismiss = { renaming = false; onDismiss() }) {
            vm.rename(c, it); renaming = false; onDismiss()
        }
        return
    }
    if (editingBudget) {
        BudgetDialog(c, currencies, budgets, vm, onDismiss = { editingBudget = false })
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (c.isSystemOther) Text(stringResource(R.string.categories_locked_hint))
                if (merging) {
                    Text(stringResource(R.string.categories_merge_into))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        mergeTargets.forEach { t ->
                            FilterChip(selected = false, onClick = { vm.merge(c, t); onDismiss() }, label = { Text(categoryName(t)) },
                                modifier = Modifier.testTag("merge_target_${t.id}"))
                        }
                    }
                } else {
                    TextButton(onClick = { renaming = true }, modifier = Modifier.testTag("cat_rename")) { Text(stringResource(R.string.categories_rename)) }
                    if (!c.isSystemOther) {
                        if (c.kind == "EXPENSE" && c.archivedAt == null) {
                            TextButton(onClick = { editingBudget = true }, modifier = Modifier.testTag("cat_budget")) { Text(stringResource(R.string.category_budget_edit)) }
                            TextButton(onClick = { choosingIcon = !choosingIcon }) { Text(stringResource(R.string.category_icon_edit)) }
                            if (choosingIcon) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                app.daftar.data.ops.CategoryOps.EXPENSE_ICONS.forEach { icon ->
                                    FilterChip(selected = c.icon == icon, onClick = { vm.updateIcon(c, icon); onDismiss() }, label = { Text(icon) })
                                }
                            }
                        }
                        if (c.archivedAt == null) {
                            TextButton(onClick = { vm.archive(c); onDismiss() }, modifier = Modifier.testTag("cat_archive")) { Text(stringResource(R.string.categories_archive)) }
                        } else if (c.mergedIntoId == null) {
                            TextButton(onClick = { vm.unarchive(c); onDismiss() }) { Text(stringResource(R.string.categories_unarchive)) }
                        }
                        if (c.mergedIntoId == null) {
                            TextButton(onClick = { merging = true }, modifier = Modifier.testTag("cat_merge")) { Text(stringResource(R.string.categories_merge)) }
                        }
                        TextButton(onClick = { vm.delete(c); onDismiss() }, modifier = Modifier.testTag("cat_delete")) { Text(stringResource(R.string.action_delete)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

@Composable
private fun BudgetDialog(c: CategoryEntity, currencies: List<UserCurrencyEntity>, budgets: List<CategoryMonthlyBudgetEntity>,
    vm: CategoriesViewModel, onDismiss: () -> Unit) {
    val defaultCurrency = currencies.firstOrNull { it.isDefault }?.code ?: currencies.firstOrNull()?.code ?: "ILS"
    var currency by rememberSaveable(c.id) { mutableStateOf(defaultCurrency) }
    var month by rememberSaveable(c.id) { mutableStateOf(vm.currentMonth) }
    val activeMonth = runCatching { YearMonth.parse(month) }.getOrDefault(YearMonth.parse(vm.currentMonth))
    val resolved = budgets.filter { it.categoryId == c.id && it.currency == currency && it.effectiveMonth <= month && (it.effectiveMonth == month || it.applyForward) }.maxByOrNull { it.effectiveMonth }
    var amount by rememberSaveable(c.id, currency, month) { mutableStateOf(resolved?.let { Money(it.amountMinor, Currency.fromCode(currency) ?: Currency.ILS).toMajor().toPlainString() }.orEmpty()) }
    var forward by rememberSaveable(c.id, currency, month) { mutableStateOf(resolved?.applyForward ?: false) }
    var invalid by rememberSaveable { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.category_budget_title, categoryName(c, decorated = false))) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (currencies.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) { currencies.forEach { cur ->
                FilterChip(selected = currency == cur.code, onClick = { currency = cur.code }, label = { Text(cur.code) })
            } }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { month = activeMonth.minusMonths(1).toString() }) { Text("‹") }
                Text(month, modifier = Modifier.padding(top = 12.dp))
                TextButton(onClick = { month = activeMonth.plusMonths(1).toString() }) { Text("›") }
            }
            OutlinedTextField(amount, { amount = it; invalid = false }, singleLine = true, label = { Text(stringResource(R.string.category_budget_amount)) })
            Row { Checkbox(checked = forward, onCheckedChange = { forward = it }); Text(stringResource(R.string.category_budget_forward), modifier = Modifier.padding(top = 12.dp)) }
            Text(stringResource(R.string.category_budget_hint), style = MaterialTheme.typography.bodySmall)
            if (invalid) Text(stringResource(R.string.category_budget_invalid), color = MaterialTheme.colorScheme.error)
        } }, confirmButton = { TextButton(onClick = {
            val selectedCurrency = Currency.fromCode(currency) ?: Currency.ILS
            val parsed = AmountParser.parse(amount, selectedCurrency)
            val money = (parsed as? app.daftar.domain.Outcome.Ok)?.value
                ?: if (isZeroBudget(amount, selectedCurrency.scale)) Money.zero(selectedCurrency) else null
            if (money == null || month != activeMonth.toString()) invalid = true else {
                vm.setBudget(c, currency, month, money.minor, forward); onDismiss()
            }
        }, modifier = Modifier.testTag("category_budget_save")) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } })
}

private fun isZeroBudget(text: String, currencyScale: Int): Boolean = runCatching {
    val normalized = buildString {
        for (char in text.trim()) when (char) {
            in '0'..'9' -> append(char)
            in '٠'..'٩' -> append('0' + (char - '٠'))
            in '۰'..'۹' -> append('0' + (char - '۰'))
            '٫', '.' -> append('.')
            '٬', ',', ' ', ' ', ' ', '⁨', '⁩', '‏', '‎' -> Unit
            else -> append(char)
        }
    }
    val value = BigDecimal(normalized)
    value.signum() == 0 && value.stripTrailingZeros().scale() <= currencyScale
}.getOrDefault(false)

@Composable
private fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true,
                label = { Text(stringResource(R.string.categories_name)) }, modifier = Modifier.testTag("category_name_field"))
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }, modifier = Modifier.testTag("category_name_ok")) { Text(stringResource(R.string.action_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

private fun CategoryError.messageRes(): Int = when (this) {
    CategoryError.IN_USE -> R.string.cat_err_in_use
    CategoryError.PROTECTED -> R.string.cat_err_protected
    CategoryError.NAME_REQUIRED -> R.string.cat_err_name
    CategoryError.INVALID_BUDGET -> R.string.cat_err_budget
    else -> R.string.cat_err_generic
}
